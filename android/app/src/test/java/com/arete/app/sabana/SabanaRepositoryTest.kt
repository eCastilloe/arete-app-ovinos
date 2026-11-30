package com.arete.app.sabana

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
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
    @Test fun productionCannotPretendItGeneratedAnExcel() = runTest {
        val repository = PendingSabanaRepository { SabanaContext("r1", "Uno", "s1", true) }
        try { repository.generate(SabanaRequest()); fail("Must wait for HU-48") }
        catch (_: SabanaUnavailableException) { }
    }
    @Test fun permissionDeniedBeforeGeneration() = runTest {
        val repository = PendingSabanaRepository { SabanaContext("r1", "Uno", "s1", false) }
        try { repository.generate(SabanaRequest()); fail("Must deny") }
        catch (_: SabanaAccessException) { }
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
