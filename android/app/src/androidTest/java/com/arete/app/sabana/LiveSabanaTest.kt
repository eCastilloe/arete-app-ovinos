package com.arete.app.sabana

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.MainActivity
import com.arete.app.data.model.SabanaDocument
import com.arete.app.data.model.SabanaReady
import com.arete.app.data.model.SabanaRequest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.URI
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Opt-in against an authorized real Demo ranch. Does not create/change animals or weights;
 * GET export can record an export in the server audit log. Never starts a receiving app.
 * Required runner arguments: liveSabana=true, apiUrl, ranchId, productorEmail, productorPassword.
 * Optional: from/to (both), includeInactive=true, expectedRows, liveSabanaUi=true, keepSession=true.
 * UI is opt-in separately: the repository/delivery check remains usable without system pickers.
 * Date/bajas arguments apply to the repository; UI uses the default unfiltered form and calendar.
 * keepSession only preserves a successful session for subsequent manual QA.
 */
@RunWith(AndroidJUnit4::class)
class LiveSabanaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val container get() = (app.applicationContext as AreteApplication).container

    @Test fun producerExportsRealWorkbookAndPreparesDelivery() {
        assumeTrue("Requires liveSabana=true", args.getString("liveSabana") == "true")
        require(BuildConfig.API_BASE_URL.startsWith("https://") &&
            BuildConfig.API_BASE_URL == args.getString("apiUrl")) { "Confirm the configured HTTPS API with apiUrl" }
        val expectedRanch = requiredArgument("ranchId")
        val email = requiredArgument("productorEmail")
        val password = requiredArgument("productorPassword")
        val request = SabanaRequest(
            args.getString("from")?.let(LocalDate::parse),
            args.getString("to")?.let(LocalDate::parse),
            args.getString("includeInactive") == "true"
        )
        require(request.validate() == null) { "Invalid test date range" }
        val evidence = File(requireNotNull(app.getExternalFilesDir(null)), "hu49-evidence")
        check(evidence.isDirectory || evidence.mkdirs())
        val report = File(evidence, "live-sabana-result.txt")
        report.writeText("HU-49 · EN CURSO\nSin cambios en animales ni pesajes.\n")
        var successful = false
        var stage = "inicio de sesión"
        try {
            val ready = runBlocking {
                container.authRepository.logout()
                // Do not expose credentials or tokens in assertion failures or reports.
                assertTrue("The authorized test account must log in",
                    withTimeout(130_000) { container.authRepository.login(email, password).isSuccess })
                stage = "selección del rancho"
                withTimeout(15_000) { container.activeRanch.context.filterNotNull().first() }
                withTimeout(130_000) { container.activeRanch.choose(expectedRanch) }
                val selected = withTimeout(15_000) {
                    container.activeRanch.context.filterNotNull().first { it.ranch.ranchId == expectedRanch }
                }
                assertEquals("Rancho Demo", selected.ranch.name)
                assertFalse(selected.isDemo)
                val context = container.sabanaRepository.getContext()
                assertEquals(expectedRanch, context.ranchId)
                assertTrue("The selected ranch must authorize export", context.canExport)
                assertFalse(context.isDemo)
                stage = "descarga real"
                withTimeout(130_000) { container.sabanaRepository.generate(request) }.also {
                    assertEquals(context, it.context)
                    assertFalse(it.document.isDemo)
                    it.document.validate()
                }
            }

            // Keep the actual downloaded bytes for independent inspection, outside the repo.
            stage = "archivo OOXML"
            val workbook = File(evidence, ready.document.fileName)
            workbook.writeBytes(ready.document.bytes)
            val rows = verifyWorkbook(workbook)
            args.getString("expectedRows")?.toInt()?.let { assertEquals(it, rows) }
            stage = "guardar y preparar compartir"
            runBlocking { verifyDelivery(ready) }
            val uiChecked = args.getString("liveSabanaUi") == "true"
            stage = "recorrido Compose"
            if (uiChecked) verifyScreen(ready.context.ranchName, evidence)
            assertEquals(expectedRanch, runBlocking { container.activeRanch.requireCurrent().ranch.ranchId })
            report.writeText(buildString {
                appendLine("HU-49 · APROBADO")
                appendLine("Cuenta real autorizada · Rancho Demo · isDemo=false")
                appendLine("Archivo: ${ready.document.fileName}")
                appendLine("Bytes: ${ready.document.bytes.size} · columnas A–X: 24 · filas de datos: $rows")
                appendLine("Nacimiento: ${request.from ?: "todas"} a ${request.to ?: "todas"} · incluir bajas: ${request.includeInactive}")
                appendLine("MIME validado por repositorio y ContentProvider; ZIP/OOXML y encabezados verificados.")
                appendLine("Guardar: bytes comprobados en URI local de prueba (no valida el selector SAF).")
                appendLine("Compartir: DISPLAY_NAME original y solo permiso temporal de lectura; no se envió.")
                appendLine("Recorrido Compose y captura: $uiChecked (sin fechas y sin bajas; calendario y quitar fecha).")
                appendLine("Los argumentos de filtros y expectedRows solo se verifican en la descarga del repositorio.")
                appendLine("No se abren selectores del sistema ni aplicaciones receptoras.")
                appendLine("No se crearon ni modificaron animales/pesajes; exportar puede registrar bitácora.")
            })
            successful = true
        } catch (failure: Throwable) {
            // Do not include exception messages/bodies: an authentication error may contain sensitive data.
            runCatching { report.writeText("HU-49 · FALLÓ\nEtapa: $stage\nTipo: ${failure.javaClass.simpleName}\n") }
            throw failure
        } finally {
            if (!successful || args.getString("keepSession") != "true") {
                runBlocking { container.authRepository.logout() }
            }
        }
    }

    private suspend fun verifyDelivery(ready: SabanaReady) {
        val intent = container.sabanaFileStore.shareIntent(ready)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(SabanaDocument.MIME, intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and (Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
        val clip = requireNotNull(intent.clipData)
        assertEquals(1, clip.itemCount)
        val uri = clip.getItemAt(0).uri
        @Suppress("DEPRECATION")
        val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals(uri, stream)
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.sabanaexports", uri.authority)
        assertEquals(SabanaDocument.MIME, app.contentResolver.getType(uri))
        requireNotNull(app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)).use {
            assertTrue(it.moveToFirst())
            assertEquals(ready.document.fileName, it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
        }
        requireNotNull(app.contentResolver.openInputStream(uri)).use {
            assertArrayEquals(ready.document.bytes, it.readBytes())
        }

        val destination = File(app.cacheDir, "sabana-exports/live-save-${UUID.randomUUID()}.xlsx")
        check(requireNotNull(destination.parentFile).isDirectory || destination.parentFile!!.mkdirs())
        try {
            destination.writeText("Previous bytes must be replaced")
            val target = FileProvider.getUriForFile(app, "${app.packageName}.sabanaexports", destination)
            container.sabanaFileStore.save(ready, target)
            assertArrayEquals(ready.document.bytes, destination.readBytes())
        } finally { destination.delete() }
    }

    private fun verifyScreen(ranchName: String, evidence: File) {
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
            compose.waitUntil(130_000) { compose.onAllNodesWithText("Inicio").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Inicio").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Generar Sábana").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Generar Sábana").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasTestTag("sabana-generate") and isEnabled()).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithTag("sabana-error").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("sabana-error").assertDoesNotExist()
            compose.onNodeWithTag("sabana-ranch").assertTextEquals(ranchName)
            compose.onNodeWithTag("sabana-demo").assertDoesNotExist()
            // The integrated form uses calendar buttons, not editable text. Select today then
            // clear it; arbitrary from/to runner filters are verified only by the repository.
            compose.onNodeWithTag("sabana-from").performScrollTo().performClick()
            compose.onNodeWithTag("sabana-date-dialog").assertExists()
            compose.onNodeWithTag("sabana-date-ok").performClick()
            compose.onNodeWithTag("sabana-from-clear").performScrollTo().performClick()
            compose.onNodeWithTag("sabana-from-clear").assertDoesNotExist()
            compose.onNodeWithTag("sabana-to-clear").assertDoesNotExist()
            compose.onNodeWithTag("sabana-include-inactive").assertIsOff()
            compose.onNodeWithTag("sabana-generate").performScrollTo().performClick()
            compose.waitUntil(130_000) {
                compose.onAllNodesWithTag("sabana-ready").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithTag("sabana-error").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("sabana-error").assertDoesNotExist()
            compose.onNodeWithTag("sabana-ready").assertTextEquals("Tu archivo está listo")
            compose.onNodeWithTag("sabana-save").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("sabana-share").performScrollTo().assertIsDisplayed().assertIsEnabled()
            capture(evidence)
            compose.onNodeWithTag("sabana-back").performClick()
            compose.onNodeWithText("Leer arete").assertExists()
            } catch (failure: Throwable) {
                runCatching { capture(evidence, "live-sabana-ui-failure.png") }
                throw failure
            }
        }
    }

    private fun capture(directory: File, name: String = "live-sabana-ready.png") {
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(directory, name).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    /** Inspect the actual server workbook, including shared-string and inline-string headers. */
    private fun verifyWorkbook(file: File): Int = ZipFile(file).use { zip ->
        listOf("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels").forEach {
            assertNotNull("Missing OOXML part $it", zip.getEntry(it))
        }
        var sheetId: String? = null
        visitXml(zip, "xl/workbook.xml") { parser ->
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "sheet" &&
                parser.getAttributeValue(null, "name") == "Sábana") {
                sheetId = parser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
            }
        }
        requireNotNull(sheetId) { "Missing Sábana worksheet" }
        var sheetPath: String? = null
        visitXml(zip, "xl/_rels/workbook.xml.rels") { parser ->
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "Relationship" &&
                parser.getAttributeValue(null, "Id") == sheetId) {
                assertNotEquals("External", parser.getAttributeValue(null, "TargetMode"))
                val target = requireNotNull(parser.getAttributeValue(null, "Target"))
                sheetPath = URI("xl/workbook.xml").resolve(target).normalize().path.removePrefix("/")
            }
        }
        val sheet = requireNotNull(sheetPath) { "Missing worksheet relationship" }
        require(sheet.startsWith("xl/worksheets/") && !sheet.contains(".."))
        val shared = mutableListOf<String>()
        if (zip.getEntry("xl/sharedStrings.xml") != null) {
            val value = StringBuilder()
            visitXml(zip, "xl/sharedStrings.xml") { parser ->
                when {
                    parser.eventType == XmlPullParser.START_TAG && parser.name == "si" -> value.setLength(0)
                    parser.eventType == XmlPullParser.START_TAG && parser.name == "t" -> value.append(parser.nextText())
                    parser.eventType == XmlPullParser.END_TAG && parser.name == "si" -> shared.add(value.toString())
                }
            }
        }
        val headers = linkedMapOf<String, String>()
        var headerRow = false
        var cell = ""
        var type: String? = null
        val value = StringBuilder()
        var dataRows = 0
        visitXml(zip, sheet) { parser ->
            when {
                parser.eventType == XmlPullParser.START_TAG && parser.name == "row" -> {
                    headerRow = parser.getAttributeValue(null, "r") == "1"
                    if (!headerRow) dataRows++
                }
                parser.eventType == XmlPullParser.START_TAG && parser.name == "c" -> {
                    cell = requireNotNull(parser.getAttributeValue(null, "r"))
                    assertTrue("Unexpected column outside A–X", cell.matches(Regex("[A-X][1-9][0-9]*")))
                    type = parser.getAttributeValue(null, "t")
                    value.setLength(0)
                }
                headerRow && parser.eventType == XmlPullParser.START_TAG && parser.name in setOf("t", "v") ->
                    value.append(parser.nextText())
                headerRow && parser.eventType == XmlPullParser.END_TAG && parser.name == "c" -> {
                    val text = if (type == "s") shared[value.toString().toInt()] else value.toString()
                    assertNull("Duplicate header position", headers.put(cell, text))
                }
            }
        }
        assertEquals(('A'..'X').map { "${it}1" }, headers.keys.toList())
        assertEquals(EXPECTED_HEADERS, headers.values.toList())
        dataRows
    }

    private fun visitXml(zip: ZipFile, path: String, action: (XmlPullParser) -> Unit) {
        val entry = requireNotNull(zip.getEntry(path)) { "Missing OOXML XML part" }
        require(entry.size in 0L..80_000_000L) { "Unexpected uncompressed XML size" }
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(input, "UTF-8")
            while (parser.next() != XmlPullParser.END_DOCUMENT) action(parser)
        }
    }

    private fun requiredArgument(name: String) = requireNotNull(args.getString(name)?.takeIf { it.isNotBlank() }) {
        "Missing runner argument $name"
    }

    companion object {
        // Public column contract in docs/02_SRS.md §3.4.1 and api/app/sabana.py (HU-47).
        private val EXPECTED_HEADERS = listOf(
            "Folio", "ADN", "Chip SINIIGA", "Fecha nacimiento", "Fecha destete", "Edad meses",
            "Edad días", "Peso nacimiento", "Peso 120 días", "Peso 150 días", "Peso a la evaluación",
            "Circ. testicular", "Peso destete", "Tipo destete/parto", "Padre", "Folio padre", "Madre",
            "Folio madre", "Raza", "Tipo de parto", "Concepción", "Color", "Sexo", "Fecha de corte"
        )
    }
}
