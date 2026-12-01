package com.arete.app.sync

import com.arete.app.data.local.entity.PendingOperationEntity.Companion.STATUS_CONFLICT
import com.arete.app.data.local.entity.PendingOperationEntity.Companion.STATUS_PENDING
import com.arete.app.data.local.entity.PendingOperationEntity.Companion.STATUS_REJECTED
import com.arete.app.data.local.entity.PendingOperationEntity.Companion.STATUS_SYNCED
import com.arete.app.data.remote.SyncApiService
import com.arete.app.data.repository.SyncOutcome
import com.arete.app.data.repository.SyncProcessor
import com.arete.app.data.repository.SyncRepository
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit

class SyncProcessorTest {
    private val server = MockWebServer()
    private val dao = MemoryPendingOperations()
    private lateinit var processor: SyncProcessor

    private lateinit var api: SyncApiService

    @Before fun setUp() {
        server.start()
        api = Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(SyncApiService.converterFactory())
            .build().create(SyncApiService::class.java)
        processor = SyncProcessor(dao, api, userSessions(), { userId -> "device-$userId" }, "Moto G24", "0.3.0")
    }

    @After fun tearDown() = server.shutdown()

    private fun results(vararg items: String) =
        MockResponse().setResponseCode(200).setBody("{\"resultados\":[" + items.joinToString(",") + "]}")

    private fun result(op: String, state: String, code: String? = null, version: Int? = null, repeated: Boolean = false) =
        JsonObject().apply {
            addProperty("op_id", op); addProperty("entidad", "animal"); addProperty("entidad_id", "id-$op")
            addProperty("estado", state); addProperty("codigo", code); addProperty("detalle", code?.let { "detalle $it" })
            addProperty("version", version); addProperty("repetida", repeated)
        }.toString()

    private fun sentOperations() = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
        .getAsJsonArray("operaciones").map { it.asJsonObject }

    @Test fun sendsContractFieldsInCaptureOrderAndMarksApplied() = runBlocking {
        dao.insert(pending("op-1")); dao.insert(pending("op-2"))
        server.enqueue(results(result("op-1", "aplicada", version = 1), result("op-2", "aplicada", version = 1)))

        assertEquals(SyncOutcome.DONE, processor.run())

        val request = server.takeRequest()
        assertEquals("/sync/push", request.path)
        val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals("device-user-1", body["dispositivo_id"].asString)
        assertEquals("Moto G24", body["modelo"].asString)
        assertEquals("0.3.0", body["version_app"].asString)
        val operations = body.getAsJsonArray("operaciones").map { it.asJsonObject }
        assertEquals(listOf("op-1", "op-2"), operations.map { it["op_id"].asString })
        with(operations.first()) {
            assertEquals("ranch-1", this["rancho_id"].asString)
            assertEquals("animal", this["entidad"].asString)
            assertEquals("id-op-1", this["entidad_id"].asString)
            assertEquals("crear", this["tipo"].asString)
            assertEquals("2026-11-28T06:15:00-06:00", this["capturado_en"].asString)
            assertTrue(this["version_base"].isJsonNull)
            // El payload viaja como objeto y conserva el null que borra el dato.
            assertTrue(this["payload"].asJsonObject["siniiga"].isJsonNull)
        }
        assertEquals(STATUS_SYNCED, dao.byOp("op-1").status)
        assertEquals(1, dao.byOp("op-2").serverVersion)
    }

    @Test fun sharedPhoneSendsTheDeviceIdOfTheSignedInUser() = runBlocking {
        // HU-41 liga cada dispositivo_id a un usuario: el encargado no reutiliza el del productor.
        dao.insert(pending("op-a", userId = "user-2"))
        server.enqueue(results(result("op-a", "aplicada", version = 1)))
        val secondUser = SyncProcessor(dao, api, userSessions("user-2"), { userId -> "device-$userId" })

        assertEquals(SyncOutcome.DONE, secondUser.run())

        val body = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
        assertEquals("device-user-2", body["dispositivo_id"].asString)
        assertEquals(STATUS_SYNCED, dao.byOp("op-a").status)
    }

    @Test fun storesRejectionsAndConflictsWithTheirReason() = runBlocking {
        dao.insert(pending("dup")); dao.insert(pending("old"))
        server.enqueue(results(result("dup", "rechazada", "DUPLICADO"), result("old", "conflicto", "CONFLICTO_VERSION", 5)))

        assertEquals(SyncOutcome.DONE, processor.run())

        assertEquals(STATUS_REJECTED, dao.byOp("dup").status)
        assertEquals("DUPLICADO", dao.byOp("dup").resultCode)
        assertEquals("detalle DUPLICADO", dao.byOp("dup").resultDetail)
        assertEquals(STATUS_CONFLICT, dao.byOp("old").status)
        assertEquals(5, dao.byOp("old").serverVersion)
    }

    @Test fun withoutSignalNothingChangesAndTheSameOpIdIsRetried() = runBlocking {
        dao.insert(pending("op-1"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertEquals(SyncOutcome.RETRY, processor.run())
        assertEquals(STATUS_PENDING, dao.byOp("op-1").status)

        // El servidor ya lo había aplicado: responde repetida y no se duplica nada.
        server.enqueue(results(result("op-1", "aplicada", version = 1, repeated = true)))
        assertEquals(SyncOutcome.DONE, processor.run())
        assertEquals(STATUS_SYNCED, dao.byOp("op-1").status)
        val retried = generateSequence { server.takeRequest(0, java.util.concurrent.TimeUnit.SECONDS) }
            .mapNotNull { runCatching { JsonParser.parseString(it.body.readUtf8()).asJsonObject }.getOrNull() }.last()
        assertEquals("op-1", retried.getAsJsonArray("operaciones")[0].asJsonObject["op_id"].asString)
    }

    @Test fun serverErrorsRetryAndForbiddenDeviceStopsWithoutTouchingTheQueue() = runBlocking {
        dao.insert(pending("op-1"))
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(SyncOutcome.RETRY, processor.run())
        server.enqueue(MockResponse().setResponseCode(403).setBody("{\"detail\":\"Este dispositivo no está autorizado para sincronizar\"}"))
        assertEquals(SyncOutcome.STOPPED, processor.run())
        assertEquals(STATUS_PENDING, dao.byOp("op-1").status)
    }

    @Test fun invalidOperationIsRejectedAndTheRestOfTheBatchIsResent() = runBlocking {
        dao.insert(pending("ok")); dao.insert(pending("bad"))
        server.enqueue(MockResponse().setResponseCode(422).setBody(
            "{\"detail\":[{\"type\":\"missing\",\"loc\":[\"body\",\"operaciones\",1,\"capturado_en\"],\"msg\":\"Field required\"}]}"))
        server.enqueue(results(result("ok", "aplicada", version = 1)))

        assertEquals(SyncOutcome.DONE, processor.run())

        assertEquals(STATUS_REJECTED, dao.byOp("bad").status)
        assertEquals(SyncProcessor.INVALID_CODE, dao.byOp("bad").resultCode)
        assertEquals(STATUS_SYNCED, dao.byOp("ok").status)
        assertEquals(listOf("ok", "bad"), sentOperations().map { it["op_id"].asString })
        assertEquals(listOf("ok"), sentOperations().map { it["op_id"].asString })
    }

    @Test fun invalidBatchWithoutAnOperationIndexKeepsEverythingPending() = runBlocking {
        dao.insert(pending("op-1"))
        server.enqueue(MockResponse().setResponseCode(422).setBody(
            "{\"detail\":[{\"type\":\"string_too_long\",\"loc\":[\"body\",\"modelo\"],\"msg\":\"too long\"}]}"))
        assertEquals(SyncOutcome.RETRY, processor.run())
        assertEquals(STATUS_PENDING, dao.byOp("op-1").status)
    }

    @Test fun unsupportedEntityStaysPendingButTheRestOfTheBatchIsSaved() = runBlocking {
        dao.insert(pending("baja")); dao.insert(pending("ok"))
        server.enqueue(results(result("baja", "rechazada", "ENTIDAD_NO_SOPORTADA"), result("ok", "aplicada", version = 1)))
        assertEquals(SyncOutcome.RETRY, processor.run())
        assertEquals(1, server.requestCount)   // no reenvía el mismo lote en seguida
        assertEquals(STATUS_PENDING, dao.byOp("baja").status)
        assertEquals(STATUS_SYNCED, dao.byOp("ok").status)
    }

    @Test fun storedDatabaseErrorIsNotRetriedForever() = runBlocking {
        dao.insert(pending("op-1"))
        server.enqueue(results(result("op-1", "rechazada", "ERROR_BD", repeated = true)))
        assertEquals(SyncOutcome.DONE, processor.run())
        assertEquals(STATUS_REJECTED, dao.byOp("op-1").status)
    }

    @Test fun missingResultKeepsTheOperationPending() = runBlocking {
        dao.insert(pending("op-1"))
        server.enqueue(results())
        assertEquals(SyncOutcome.RETRY, processor.run())
        assertEquals(STATUS_PENDING, dao.byOp("op-1").status)
    }

    @Test fun sendsInBatchesOfOneHundred() = runBlocking {
        repeat(150) { dao.insert(pending("op-$it")) }
        server.enqueue(results(*(0 until 100).map { result("op-$it", "aplicada", version = 1) }.toTypedArray()))
        server.enqueue(results(*(100 until 150).map { result("op-$it", "aplicada", version = 1) }.toTypedArray()))
        assertEquals(SyncOutcome.DONE, processor.run())
        assertEquals(100, sentOperations().size)
        assertEquals("op-100", sentOperations().first()["op_id"].asString)
    }

    @Test fun onlySendsWhatTheSignedInUserCaptured() = runBlocking {
        dao.insert(pending("other", userId = "user-2"))
        assertEquals(SyncOutcome.DONE, processor.run())
        assertEquals(0, server.requestCount)
    }

    @Test fun pendingCountOnlyIncludesTheSignedInUser() = runBlocking {
        dao.insert(pending("mine")); dao.insert(pending("other", userId = "user-2"))
        assertEquals(1, SyncRepository(dao, userSessions()).pendingCount.first())
        assertEquals(0, SyncRepository(dao, userSessions(demo = true)).pendingCount.first())
    }
}
