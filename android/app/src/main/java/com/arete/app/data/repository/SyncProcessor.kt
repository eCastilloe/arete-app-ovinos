package com.arete.app.data.repository

import com.arete.app.data.local.SessionStore
import com.arete.app.data.local.dao.PendingOperationDao
import com.arete.app.data.local.entity.PendingOperationEntity
import com.arete.app.data.remote.SyncApiService
import com.arete.app.data.remote.SyncOperationDto
import com.arete.app.data.remote.SyncPushRequest
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import java.io.IOException

enum class SyncOutcome {
    DONE,       // no queda nada que enviar por ahora
    RETRY,      // falla temporal (sin señal, servidor dormido): WorkManager reintenta con espera
    STOPPED     // el servidor no acepta este celular; reintentar no sirve
}

/**
 * El "cartero" de la cola offline (HU-42): manda lo pendiente a POST /sync/push en lotes
 * de 100, en orden de captura, y guarda lo que respondió el servidor por cada operación.
 */
class SyncProcessor(
    private val dao: PendingOperationDao,
    private val api: SyncApiService,
    private val sessions: SessionStore,
    private val deviceId: (userId: String) -> String,
    private val deviceModel: String? = null,
    private val appVersion: String? = null
) {
    suspend fun run(): SyncOutcome {
        // Solo se envía lo capturado por quien tiene la sesión abierta.
        val userId = sessions.getSession()?.takeUnless { it.isDemo }?.userId ?: return SyncOutcome.DONE
        while (true) {
            val batch = dao.nextBatch(userId, BATCH_SIZE)
            if (batch.isEmpty()) return SyncOutcome.DONE

            val response = try {
                api.push(SyncPushRequest(deviceId(userId), deviceModel, appVersion, batch.map(::toDto)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                return SyncOutcome.RETRY        // sin señal, timeout o sesión que no se pudo renovar
            }

            when {
                // El dispositivo de este usuario fue revocado: la cola se conserva intacta.
                response.code() == 403 -> return SyncOutcome.STOPPED
                // Solo se rechazan las operaciones que el servidor señala; el resto se reenvía.
                // Si el error no apunta a ninguna (p. ej. dispositivo_id), nada se pierde: se espera.
                response.code() == 422 -> {
                    val invalid = invalidIndexes(response.errorBody()?.string()).mapNotNull(batch::getOrNull)
                    if (invalid.isEmpty()) return SyncOutcome.RETRY
                    invalid.forEach { dao.saveResult(it.opId, PendingOperationEntity.STATUS_REJECTED,
                        INVALID_CODE, "El servidor no aceptó el formato de esta captura.", null) }
                    continue
                }
                !response.isSuccessful -> return SyncOutcome.RETRY   // 401, 5xx, Render despertando…
            }

            val results = response.body()?.results.orEmpty().associateBy { it.opId }
            var pendingLeft = false
            for (operation in batch) {
                val result = results[operation.opId]
                if (result == null) { pendingLeft = true; continue }
                when {
                    result.state == "aplicada" -> dao.saveResult(operation.opId,
                        PendingOperationEntity.STATUS_SYNCED, null, null, result.version)
                    result.state == "conflicto" -> dao.saveResult(operation.opId,
                        PendingOperationEntity.STATUS_CONFLICT, result.code, result.detail, result.version)
                    // Rechazos temporales: se reintentan con el mismo op_id. Si el servidor ya lo
                    // tenía guardado (repetida), reintentar daría lo mismo y se deja como rechazada.
                    result.code in RETRYABLE_CODES && !result.repeated -> pendingLeft = true
                    else -> dao.saveResult(operation.opId,
                        PendingOperationEntity.STATUS_REJECTED, result.code, result.detail, result.version)
                }
            }
            // Si algo sigue pendiente, no se vuelve a pedir el mismo lote en seguida: se espera.
            if (pendingLeft) return SyncOutcome.RETRY
        }
    }

    private fun toDto(operation: PendingOperationEntity) = SyncOperationDto(
        opId = operation.opId, ranchId = operation.ranchId, entity = operation.entityName,
        entityId = operation.entityId, type = operation.operationType, baseVersion = operation.baseVersion,
        capturedAt = operation.capturedAt, payload = JsonParser.parseString(operation.payload)
    )

    /** Índices de "operaciones" que señala un 422 de FastAPI: loc = ["body", "operaciones", i, ...]. */
    private fun invalidIndexes(errorBody: String?): Set<Int> = runCatching {
        JsonParser.parseString(errorBody).asJsonObject.getAsJsonArray("detail").mapNotNull { error ->
            val loc = error.asJsonObject.getAsJsonArray("loc") ?: return@mapNotNull null
            if (loc.size() < 3 || loc[0].asString != "body" || loc[1].asString != "operaciones") return@mapNotNull null
            loc[2].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
        }.toSet()
    }.getOrDefault(emptySet())

    companion object {
        const val BATCH_SIZE = 100   // máximo de HU-41
        const val INVALID_CODE = "DATOS_INVALIDOS"
        // ENTIDAD_NO_SOPORTADA: la API todavía no existe (bajas, eventos). ERROR_BD: falla temporal.
        val RETRYABLE_CODES = setOf("ENTIDAD_NO_SOPORTADA", "ERROR_BD")
    }
}
