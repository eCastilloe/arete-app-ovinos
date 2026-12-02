package com.arete.app.sync

import com.arete.app.data.repository.OfflineQueue
import com.arete.app.data.repository.OfflineQueueUnavailableException
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class OfflineQueueTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-28T12:15:00Z"), ZoneId.of("America/Mexico_City"))

    @Test fun storesTheOperationWithZonedCaptureTimeAndRequestsSync() = runBlocking {
        val dao = MemoryPendingOperations()
        var requested = 0
        val queue = OfflineQueue(dao, userSessions(), { requested++ }, clock)
        val opId = queue.enqueue("ranch-1", "animal", "animal-1", "actualizar", JsonObject().apply { addProperty("folio", "A1") }, 3)

        val row = dao.byOp(opId)
        assertEquals("2026-11-28T06:15:00-06:00", row.capturedAt)
        assertEquals("user-1", row.userId)
        assertEquals(3, row.baseVersion)
        assertEquals("{\"folio\":\"A1\"}", row.payload)
        assertEquals(1, requested)
        // Cada captura lleva su propio op_id, aunque sea del mismo animal.
        assertNotEquals(opId, queue.enqueue("ranch-1", "animal", "animal-1", "actualizar", JsonObject(), 3))
    }

    @Test(expected = OfflineQueueUnavailableException::class)
    fun demoSessionNeverQueues(): Unit = runBlocking {
        OfflineQueue(MemoryPendingOperations(), userSessions(demo = true), {}, clock)
            .enqueue("ranch-1", "animal", "animal-1", "crear", JsonObject())
        Unit
    }
}
