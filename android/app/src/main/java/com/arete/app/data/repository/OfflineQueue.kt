package com.arete.app.data.repository

import com.arete.app.data.local.SessionStore
import com.arete.app.data.local.dao.PendingOperationDao
import com.arete.app.data.local.entity.PendingOperationEntity
import com.google.gson.JsonObject
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** No hay una sesión real para encolar (sin sesión o en modo demo). */
class OfflineQueueUnavailableException : IllegalStateException("No hay una sesión para guardar en el celular.")

/**
 * Buzón de salida (HU-42): guarda en el celular lo que no pudo enviarse y pide al
 * SyncWorker que lo mande cuando haya señal.
 */
class OfflineQueue(
    private val dao: PendingOperationDao,
    private val sessions: SessionStore,
    private val requestSync: () -> Unit,
    private val clock: Clock = Clock.system(ZoneId.of("America/Mexico_City"))
) {
    /** Regresa el op_id de la operación encolada. */
    suspend fun enqueue(ranchId: String, entity: String, entityId: String, type: String,
                        payload: JsonObject, baseVersion: Int? = null): String {
        val userId = sessions.getSession()?.takeUnless { it.isDemo }?.userId
            ?: throw OfflineQueueUnavailableException()
        val opId = UUID.randomUUID().toString()
        dao.insert(PendingOperationEntity(
            opId = opId, ranchId = ranchId, userId = userId, entityName = entity, entityId = entityId,
            operationType = type, payload = payload.toString(), baseVersion = baseVersion,
            // HU-41 exige la hora del celular con zona; en un parto decide la ventana del mes (OV002).
            capturedAt = OffsetDateTime.now(clock).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        ))
        requestSync()
        return opId
    }
}
