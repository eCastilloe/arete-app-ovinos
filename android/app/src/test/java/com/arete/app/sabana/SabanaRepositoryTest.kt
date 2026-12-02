package com.arete.app.sabana

import com.arete.app.data.model.*
import com.arete.app.data.remote.SabanaApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import kotlinx.coroutines.test.runTest
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.time.LocalDate
import java.util.zip.ZipInputStream

class SabanaRepositoryTest {
    private val ranch = RanchAccessDto("r1", "Rancho Uno", "encargado", "membresia", true, true, true, false)
    private fun active(dto: RanchAccessDto = ranch, revision: Long = 0, session: String = "s1") =
        RanchContext(session, revision, dto, listOf(dto))

    // ---------- Contexto: rancho activo de HU-14 ----------

    @Test fun withoutActiveRanchThereIsNoContext() {
        assertNull(sabanaContext(null))
    }

    @Test fun usesTheActiveRanchAndItsExportPermission() {
        val context = sabanaContext(active())!!
        assertEquals("r1", context.ranchId)
        assertEquals("Rancho Uno", context.ranchName)
        assertTrue(context.canExport)
        assertFalse(sabanaContext(active(ranch.copy(canExport = false)))!!.canExport)
    }

    @Test fun producerAndAssociationAlwaysExportLikeTheServer() {
        for (role in listOf("productor", "admin", "tecnico")) {
            assertTrue(role, sabanaContext(active(ranch.copy(role = role, canExport = false)))!!.canExport)
        }
        assertFalse(sabanaContext(active(ranch.copy(role = "veterinario", canExport = false)))!!.canExport)
    }

    @Test fun keyChangesWithSessionRanchChoiceOrPermissions() {
        val key = sabanaContext(active())!!.sessionKey
        assertEquals(key, sabanaContext(active())!!.sessionKey)
        listOf(active(session = "s2"), active(revision = 1), active(ranch.copy(ranchId = "r2")),
            active(ranch.copy(canExport = false))).forEach {
            assertNotEquals(key, sabanaContext(it)!!.sessionKey)
        }
    }

    @Test fun birthDatesAreOptionalPairedAndOrdered() {
        val date = LocalDate.of(2024, 2, 29)
        assertNull(SabanaRequest().validate())
        assertNull(SabanaRequest(date, date).validate())
        assertNotNull(SabanaRequest(from = date).validate())
        assertNotNull(SabanaRequest(to = date).validate())
        assertNotNull(SabanaRequest(date, date.minusDays(1)).validate())
    }

    // ---------- Descarga real (HU-48) ----------

    private class FakeApi(var response: () -> Response<ResponseBody>) : SabanaApiService {
        val calls = mutableListOf<List<Any?>>()
        override suspend fun export(ranchId: String, from: String?, to: String?, includeInactive: Boolean): Response<ResponseBody> {
            calls += listOf(ranchId, from, to, includeInactive)
            return response()
        }
    }

    private val xlsx = byteArrayOf(0x50, 0x4b, 3, 4)
    private fun ok(disposition: String = "attachment; filename=\"Sabana_Rancho_Uno_2026-12-01.xlsx\"; " +
            "filename*=UTF-8''Sabana_Rancho_Uno_2026-12-01.xlsx") =
        Response.success(xlsx.toResponseBody(SabanaDocument.MIME.toMediaType()), headersOf("Content-Disposition", disposition))

    @Test fun downloadsTheActiveRanchWithFiltersAndServerFileName() = runTest {
        val api = FakeApi { ok() }
        val repository = RemoteSabanaRepository(api) { sabanaContext(active()) }
        val ready = repository.generate(SabanaRequest(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30), true))
        assertEquals(listOf(listOf<Any?>("r1", "2026-06-01", "2026-06-30", true)), api.calls)
        assertEquals("Sabana_Rancho_Uno_2026-12-01.xlsx", ready.document.fileName)
        assertArrayEquals(xlsx, ready.document.bytes)
        assertFalse(ready.document.isDemo)
        assertEquals("r1", ready.context.ranchId)
    }

    @Test fun withoutFiltersSendsNoDates() = runTest {
        val api = FakeApi { ok() }
        RemoteSabanaRepository(api) { sabanaContext(active()) }.generate(SabanaRequest())
        assertEquals(listOf(listOf<Any?>("r1", null, null, false)), api.calls)
    }

    @Test fun withoutPermissionTheServerIsNotCalled() = runTest {
        val api = FakeApi { ok() }
        val repository = RemoteSabanaRepository(api) { sabanaContext(active(ranch.copy(canExport = false))) }
        try { repository.generate(SabanaRequest()); fail("Debe negar") } catch (_: SabanaAccessException) { }
        assertTrue(api.calls.isEmpty())
    }

    @Test fun serverErrorsKeepTheirCodeForTheMessage() = runTest {
        val api = FakeApi { Response.error(403, "{}".toResponseBody(null)) }
        try {
            RemoteSabanaRepository(api) { sabanaContext(active()) }.generate(SabanaRequest())
            fail("Debe fallar")
        } catch (e: HttpException) { assertEquals(403, e.code()) }
    }

    @Test fun fileFromARanchThatStoppedBeingActiveIsDiscarded() = runTest {
        var current = active()
        val api = FakeApi { current = active(ranch.copy(ranchId = "r2", name = "Rancho Dos")); ok() }
        try {
            RemoteSabanaRepository(api) { sabanaContext(current) }.generate(SabanaRequest())
            fail("Debe descartar")
        } catch (_: SabanaAccessException) { }
    }

    @Test fun unsafeOrMissingFileNamesFallBackToSabanaXlsx() {
        assertEquals("Sabana.xlsx", RemoteSabanaRepository.fileName(null))
        assertEquals("Sabana.xlsx", RemoteSabanaRepository.fileName("attachment; filename=\"../../evil.xlsx\""))
        assertEquals("Sabana.xlsx", RemoteSabanaRepository.fileName("attachment; filename=\"reporte.pdf\""))
        assertEquals("Sabana.xlsx", RemoteSabanaRepository.fileName("attachment; filename*=UTF-8''reporte..xlsx"))
        assertEquals("Sabana_R2_2026-01-05.xlsx",
            RemoteSabanaRepository.fileName("attachment; filename*=UTF-8''Sabana_R2_2026-01-05.xlsx"))
    }

    @Test fun successfulHttpResponseWithWrongMimeEmptyOrInvalidBytesIsNotReady() = runTest {
        val bodies = listOf(
            xlsx.toResponseBody("text/html".toMediaType()),
            xlsx.toResponseBody(null),
            byteArrayOf().toResponseBody(SabanaDocument.MIME.toMediaType()),
            "<html>Inicia sesión</html>".toResponseBody(SabanaDocument.MIME.toMediaType()),
            byteArrayOf(0x50, 0x4b, 0, 0).toResponseBody(SabanaDocument.MIME.toMediaType())
        )
        for (body in bodies) {
            val api = FakeApi { Response.success(body) }
            try {
                RemoteSabanaRepository(api) { sabanaContext(active()) }.generate(SabanaRequest())
                fail("No debe anunciar un archivo inválido como listo")
            } catch (_: IllegalArgumentException) { }
        }
    }

    private fun streamingBody(bytes: ByteArray, declaredLength: Long): ResponseBody = object : ResponseBody() {
        private val buffer = Buffer().write(bytes)
        override fun contentType() = SabanaDocument.MIME.toMediaType()
        override fun contentLength() = declaredLength
        override fun source(): BufferedSource = buffer
    }

    @Test fun oversizedDeclaredAndUnknownLengthResponsesAreRejectedBeforeDelivery() = runTest {
        val bodies = listOf(
            streamingBody(xlsx, SabanaDocument.MAX_BYTES.toLong() + 1),
            streamingBody(ByteArray(SabanaDocument.MAX_BYTES + 1), -1)
        )
        for (body in bodies) {
            val api = FakeApi { Response.success(body) }
            try {
                RemoteSabanaRepository(api) { sabanaContext(active()) }.generate(SabanaRequest())
                fail("La descarga debe respetar el límite aunque falte Content-Length")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun incompleteResponseIsRejectedAndValidUnknownLengthIsAccepted() = runTest {
        val api = FakeApi { Response.success(streamingBody(xlsx, xlsx.size.toLong() + 2)) }
        val repository = RemoteSabanaRepository(api) { sabanaContext(active()) }
        try {
            repository.generate(SabanaRequest())
            fail("La longitud declarada no coincide con la descarga")
        } catch (_: IllegalArgumentException) { }
        api.response = { Response.success(streamingBody(xlsx, -1)) }
        assertArrayEquals(xlsx, repository.generate(SabanaRequest()).document.bytes)
    }

    // ---------- Archivo de prueba (solo debug, sesión demo) ----------

    @Test fun debugFixtureIsAnExplicitSampleWithNoAnimalRows() {
        val bytes = DemoSabanaFile.create(SabanaRequest(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), true))
        val entries = mutableMapOf<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8) }
        }
        assertTrue(entries.keys.containsAll(listOf("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml")))
        val sheet = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("SIN ANIMALES REALES"))
        assertTrue(sheet.contains("2026-01-01 a 2026-02-01"))
        assertTrue(sheet.contains("Incluir bajas: true"))
        assertEquals(1, "<row ".toRegex().findAll(sheet).count())
    }
}
