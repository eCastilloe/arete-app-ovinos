package com.arete.app.animal

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID

class AnimalDischargeTest {
    private val today = LocalDate.of(2026, 11, 28)
    private val record = AnimalRecord("animal", "ranch", AnimalForm(folio = "HU22", birthDate = "01/01/2020"), lastWeightKg = 42.0)
    private val ranch = RanchAccessDto("ranch", "Rancho", "productor", "rancho", true, true, true, false)
    private val identity = AuthSession("access", "refresh", Long.MAX_VALUE, Long.MAX_VALUE, sessionId = "session")
    private val sale = DischargeForm(DischargeType.SALE, "28/11/2026")
    private val operation = AnimalDischarge("00000000-0000-4000-8000-000000000022", sale)

    @Test fun rejectsMissingReasonInvalidFutureAndBeforeBirthDates() {
        assertTrue("type" in validateDischarge(sale.copy(type = null), record, today))
        listOf("31/02/2026", "29/11/2026", "31/12/2019", "").forEach {
            assertTrue(it, "date" in validateDischarge(sale.copy(date = it), record, today))
        }
        assertTrue(validateDischarge(sale.copy(date = "01/01/2020"), record, today).isEmpty())
    }
    @Test fun deathRequiresCauseOrNotesAndLimitsApplyToTrimmedText() {
        val death = sale.copy(type = DischargeType.DEATH)
        assertTrue("cause" in validateDischarge(death.copy(cause = "  "), record, today))
        assertTrue(validateDischarge(death.copy(notes = "Observación"), record, today).isEmpty())
        assertEquals(setOf("cause", "notes"), validateDischarge(death.copy(cause = "a".repeat(251), notes = "a".repeat(501)), record, today).keys)
    }
    @Test fun saleAndCullDoNotRequireDeathCause() {
        listOf(DischargeType.SALE, DischargeType.CULL).forEach {
            assertTrue(validateDischarge(sale.copy(type = it), record, today).isEmpty())
        }
    }

    private fun serverTest(block: suspend (MockWebServer, RemoteAnimalDischargeRepository) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val api = Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build().create(DischargeApiService::class.java)
            block(server, RemoteAnimalDischargeRepository({ record }, api, { listOf(ranch) }, { identity }, { today }))
        }
    }
    private fun response(id: String = operation.id) = """{"id":"$id","animal_id":"animal","tipo":"venta","fecha":"2026-11-28","situacion":"vendido","madre_en_mantenimiento":false}"""

    @Test fun postUsesConfirmedContractAndIsoDate() = serverTest { server, repo ->
        server.enqueue(MockResponse().setResponseCode(201).setBody(response()))
        repo.discharge(repo.loadDischarge(record.id), operation.copy(form = sale.copy(cause = " venta ", notes = " ")))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method); assertEquals("/animales/animal/baja", sent.path)
        val body = JsonParser.parseString(sent.body.readUtf8()).asJsonObject
        assertEquals(setOf("id", "tipo", "fecha", "causa"), body.keySet())
        assertEquals("2026-11-28", body["fecha"].asString)
        assertEquals(operation.id, body["id"].asString)
        assertEquals("venta", body["causa"].asString)
    }
    @Test fun mismatchedSuccessCannotClaimTheDischargeSucceeded() = serverTest { server, repo ->
        server.enqueue(MockResponse().setResponseCode(201).setBody(response("another-operation")))
        val error = runCatching { repo.discharge(repo.loadDischarge(record.id), operation) }.exceptionOrNull() as DischargeException
        assertTrue(error.reloadRequired)
    }
    @Test fun permissionConflictUnavailableAndServerErrorsRequireReload() = serverTest { server, repo ->
        val context = repo.loadDischarge(record.id)
        listOf(401, 403, 404, 409, 500).forEach { status ->
            server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
            val error = runCatching { repo.discharge(context, operation) }.exceptionOrNull() as DischargeException
            assertTrue("status $status", error.reloadRequired)
        }
        assertEquals(5, server.requestCount)
    }
    @Test fun validationFailureAllowsCorrectingDraftWithoutClaimingSuccess() = serverTest { server, repo ->
        server.enqueue(MockResponse().setResponseCode(422).setBody("{}"))
        val error = runCatching { repo.discharge(repo.loadDischarge(record.id), operation) }.exceptionOrNull() as DischargeException
        assertFalse(error.reloadRequired)
    }
    @Test fun sessionRanchPermissionAndInactiveChangesPreventPost() = runBlocking {
        var writes = 0
        val api = object : DischargeApiService { override suspend fun discharge(id: String, body: DischargeRequest): retrofit2.Response<DischargeResponse> { writes++; error("must not write") } }
        var current = record
        var access = ranch
        var session = identity
        val repo = RemoteAnimalDischargeRepository({ current }, api, { listOf(access) }, { session }, { today })
        val context = repo.loadDischarge(record.id)
        access = ranch.copy(canEdit = false)
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        access = ranch; current = record.copy(situation = AnimalSituation.DEAD)
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        current = record.copy(ranchId = "another-ranch")
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        current = record; session = identity.copy(sessionId = "another-login")
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        assertEquals(0, writes)
    }
    @Test fun ranchChangeBeforeSendingPreventsPost() = runBlocking {
        // HU-14: si el rancho activo cambió desde que se abrió la pantalla, la baja no se envía.
        var writes = 0
        val api = object : DischargeApiService { override suspend fun discharge(id: String, body: DischargeRequest): retrofit2.Response<DischargeResponse> { writes++; throw IOException("no debió enviarse") } }
        val repo = RemoteAnimalDischargeRepository({ record }, api, { listOf(ranch) }, { identity }, { today },
            beforeWrite = { throw RanchChangedException() })
        val error = runCatching { repo.discharge(repo.loadDischarge(record.id), operation) }.exceptionOrNull() as DischargeException
        assertTrue(error.reloadRequired); assertEquals(0, writes)
    }
    @Test fun timeoutIsAmbiguousAndDoesNotAutomaticallyRepeat() = runBlocking {
        var writes = 0
        val api = object : DischargeApiService { override suspend fun discharge(id: String, body: DischargeRequest): retrofit2.Response<DischargeResponse> { writes++; throw IOException("timeout") } }
        val repo = RemoteAnimalDischargeRepository({ record }, api, { listOf(ranch) }, { identity }, { today })
        val error = runCatching { repo.discharge(repo.loadDischarge(record.id), operation) }.exceptionOrNull() as DischargeException
        assertTrue(error.reloadRequired); assertEquals(1, writes)
    }
    @Test fun demoPersistsEveryReasonPreservesRecordAndRejectsSecondDischarge() = runBlocking {
        val file = File.createTempFile("hu22-", ".json").also { it.delete() }
        try {
            val repo = DemoAnimalRepository(file, { true })
            val initial = repo.load()
            DischargeType.entries.forEachIndexed { index, type ->
                val before = repo.loadDischarge("animal-$index")
                val change = AnimalDischarge(UUID.randomUUID().toString(), sale.copy(type = type, cause = "Prueba local"))
                repo.discharge(before, change)
                val after = DemoAnimalRepository(file, { true }).loadDischarge(before.animal.id)
                assertEquals(type.situation, after.animal.situation)
                assertEquals(before.animal.form, after.animal.form)
                assertEquals(before.animal.lastWeightKg, after.animal.lastWeightKg)
                assertEquals(change, after.animal.discharge)
                assertFalse(after.canDischarge)
                assertTrue(runCatching { repo.discharge(before, change) }.isFailure)
            }
            assertEquals(initial.animals.size, repo.load().animals.size)
        } finally { file.delete() }
    }
    @Test fun demoCannotWriteWhenSessionOrPermissionIsRevoked() = runBlocking {
        val file = File.createTempFile("hu22-", ".json").also { it.delete() }
        var allowed = true
        var demo = true
        val repo = DemoAnimalRepository(file, { demo }, { allowed })
        val context = repo.loadDischarge("animal-0")
        allowed = false
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        allowed = true; demo = false
        assertTrue(runCatching { repo.discharge(context, operation) }.isFailure)
        assertFalse(file.exists())
    }
}
