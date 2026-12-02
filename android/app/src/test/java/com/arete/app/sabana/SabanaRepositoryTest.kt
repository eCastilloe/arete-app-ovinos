package com.arete.app.sabana

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.remote.SabanaApiService
import com.arete.app.data.repository.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import retrofit2.HttpException
import retrofit2.Retrofit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.zip.ZipInputStream

class SabanaRepositoryTest {
    private val ranch = RanchAccessDto("r1", "Rancho Uno", "productor", "propietario", true, true, true, false)
    private fun session() = AuthSession("token", "refresh", 100, 10_000, userId = "u1", ranches = listOf(ranch), sessionId = "s1")
    @Test fun missingOrExpiredSessionDoesNotExposeRanch() {
        assertNull(sabanaContext(null))
        assertNull(sabanaContext(session().copy(refreshExpiresAt = 0), now = 1))
        assertNull(sabanaContext(session().copy(userId = null), now = 1))
    }
    @Test fun demoRequiresExplicitDebugOptIn() {
        assertNull(sabanaContext(AuthSession.demo()))
        assertTrue(sabanaContext(AuthSession.demo(), true)!!.isDemo)
    }
    @Test fun keySurvivesTokenRotationButNotIdentityRanchOrPermissions() {
        val original = session()
        val key = sabanaContext(original, now = 1)!!.sessionKey
        assertEquals(key, sabanaContext(original.copy(accessToken = "new", refreshToken = "new"), now = 1)!!.sessionKey)
        listOf(original.copy(userId = "u2"), original.copy(sessionId = "s2"),
            original.copy(ranches = listOf(ranch.copy(ranchId = "r2"))),
            original.copy(ranches = listOf(ranch.copy(canExport = false)))).forEach {
            assertNotEquals(key, sabanaContext(it, now = 1)!!.sessionKey)
        }
    }
    @Test fun doesNotSelectAnotherRanchToGainExportPermission() {
        val current = session().copy(ranches = listOf(ranch.copy(canExport = false), ranch.copy(ranchId = "r2")))
        assertFalse(sabanaContext(current, now = 1)!!.canExport)
        assertEquals("r1", sabanaContext(current, now = 1)!!.ranchId)
    }
    @Test fun birthDatesAreOptionalPairedAndOrdered() {
        val date = LocalDate.of(2024, 2, 29)
        assertNull(SabanaRequest().validate())
        assertNull(SabanaRequest(date, date).validate())
        assertNotNull(SabanaRequest(from = date).validate())
        assertNotNull(SabanaRequest(to = date).validate())
        assertNotNull(SabanaRequest(date, date.minusDays(1)).validate())
    }
    @Test fun usesTheActiveRanchOfHu14() {
        // Con dos ranchos, la Sábana es la del rancho elegido en la cabecera, no la del primero.
        val two = session().copy(ranches = listOf(ranch, ranch.copy(ranchId = "r2", name = "Rancho Dos")), activeRanchId = "r2")
        assertEquals("r2", sabanaContext(two, now = 1)!!.ranchId)
        // Cambiar de rancho invalida un archivo generado antes.
        assertNotEquals(sabanaContext(two, now = 1)!!.sessionKey,
            sabanaContext(two.copy(activeRanchId = "r1", ranchRevision = 1), now = 1)!!.sessionKey)
    }

    private val server = MockWebServer()
    @After fun stop() = server.shutdown()
    private fun remote(context: () -> SabanaContext): SabanaRepository {
        server.start()
        val api = Retrofit.Builder().baseUrl(server.url("/")).build().create(SabanaApiService::class.java)
        return RemoteSabanaRepository(api) { context() }
    }
    private val xlsx = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3)

    @Test fun downloadsTheExcelOfTheActiveRanchWithItsName() = runTest {
        val repository = remote { SabanaContext("r1", "Rancho Uno", "s1", true) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(xlsx))
            .setHeader("Content-Disposition", "attachment; filename=\"Sabana_La_Pena_2026-12-03.xlsx\"; " +
                "filename*=UTF-8''Sabana_La_Pe%C3%B1a_2026-12-03.xlsx"))
        val ready = repository.generate(SabanaRequest(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), true))
        val request = server.takeRequest()
        assertEquals("/ranchos/r1/sabana?desde=2026-01-01&hasta=2026-12-31&incluir_bajas=true", request.path)
        assertEquals("Sabana_La_Peña_2026-12-03.xlsx", ready.document.fileName)
        assertArrayEquals(xlsx, ready.document.bytes)
        assertFalse(ready.document.isDemo)
    }

    @Test fun withoutFiltersSendsOnlyIncludeInactiveFalse() = runTest {
        val repository = remote { SabanaContext("r1", "Rancho Uno", "s1", true) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(xlsx)))
        val ready = repository.generate(SabanaRequest())
        assertEquals("/ranchos/r1/sabana?incluir_bajas=false", server.takeRequest().path)
        assertEquals("Sabana_Rancho Uno.xlsx", ready.document.fileName)
    }

    @Test fun permissionDeniedBeforeOrByTheServer() = runTest {
        val denied = remote { SabanaContext("r1", "Uno", "s1", false) }
        try { denied.generate(SabanaRequest()); fail("Must deny") } catch (_: SabanaAccessException) { }
        assertEquals(0, server.requestCount)
    }

    @Test fun serverRefusalOrRanchChangeDiscardsTheFile() = runTest {
        var reads = 0
        // La primera lectura es antes de pedir el archivo; desde la tercera, el rancho ya cambió.
        val repository = remote { SabanaContext("r1", "Uno", if (++reads >= 3) "s2" else "s1", true) }
        server.enqueue(MockResponse().setResponseCode(403))
        try { repository.generate(SabanaRequest()); fail("403 must deny") } catch (_: SabanaAccessException) { }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(xlsx)))
        try { repository.generate(SabanaRequest()); fail("Changed ranch must discard") } catch (_: SabanaAccessException) { }
    }

    @Test fun serverErrorsKeepTheirCodeForTheMessage() = runTest {
        val repository = remote { SabanaContext("r1", "Uno", "s1", true) }
        server.enqueue(MockResponse().setResponseCode(503))
        try { repository.generate(SabanaRequest()); fail("503") } catch (e: HttpException) { assertEquals(503, e.code()) }
    }

    @Test fun fileNameHeaderVariants() {
        assertEquals("Sabana_Ñandú_2026-12-01.xlsx", RemoteSabanaRepository.fileNameFrom(
            "attachment; filename=\"x.xlsx\"; filename*=UTF-8''Sabana_%C3%91and%C3%BA_2026-12-01.xlsx"))
        assertEquals("Sabana_A.xlsx", RemoteSabanaRepository.fileNameFrom("attachment; filename=\"Sabana_A.xlsx\""))
        assertNull(RemoteSabanaRepository.fileNameFrom(null))
    }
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
