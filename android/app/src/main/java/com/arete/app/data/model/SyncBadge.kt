package com.arete.app.data.model

import com.arete.app.data.local.entity.PendingOperationEntity
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/** HU-43: estado de sincronización de un registro capturado en este celular (RF-14). */
enum class SyncState { PENDING, SYNCED, REJECTED }

data class SyncBadge(val state: SyncState, val reason: String? = null) {
    val label: String get() = when (state) {
        SyncState.PENDING -> "Pendiente de sincronizar"
        SyncState.SYNCED -> "Sincronizado"
        SyncState.REJECTED -> "No se pudo enviar" + (reason?.let { ": $it" } ?: "")
    }
}

/** Cuánto tiempo se muestra "Sincronizado" después de que el servidor aceptó el cambio. */
val SyncedBadgeWindow: Duration = Duration.ofHours(24)

/**
 * Estado de cada registro según la última operación capturada para él (en orden de captura).
 * Un registro sin operaciones, o sincronizado hace más de [SyncedBadgeWindow], no lleva marca.
 */
fun syncBadges(operations: List<PendingOperationEntity>, now: Instant): Map<String, SyncBadge> =
    operations.groupBy { it.entityId }.mapNotNull { (entityId, ops) ->
        val last = ops.maxBy { it.sequence }
        val badge = when (last.status) {
            PendingOperationEntity.STATUS_PENDING -> SyncBadge(SyncState.PENDING)
            PendingOperationEntity.STATUS_REJECTED, PendingOperationEntity.STATUS_CONFLICT ->
                SyncBadge(SyncState.REJECTED, rejectionReason(last))
            PendingOperationEntity.STATUS_SYNCED -> {
                // Filas anteriores a la v4 no tienen hora de respuesta: se usa la de captura.
                val accepted = last.resolvedAt?.let(Instant::ofEpochMilli)
                    ?: runCatching { OffsetDateTime.parse(last.capturedAt).toInstant() }.getOrNull()
                if (accepted != null && Duration.between(accepted, now) <= SyncedBadgeWindow) SyncBadge(SyncState.SYNCED) else null
            }
            else -> null
        }
        badge?.let { entityId to it }
    }.toMap()

/** Motivo para el productor: el detalle del servidor y, si no viene, uno según el código. */
fun rejectionReason(operation: PendingOperationEntity): String {
    operation.resultDetail?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.trimEnd('.') }
    return when (operation.status) {
        PendingOperationEntity.STATUS_CONFLICT -> "otra persona cambió esta ficha antes de que llegara tu cambio"
        else -> when (operation.resultCode) {
            "SIN_ACCESO", "NO_ENCONTRADO" -> "ya no tienes acceso a este rancho"
            "DUPLICADO" -> "ese registro ya existe en el servidor"
            "LOTE_INVALIDO", "DATOS_INVALIDOS" -> "el servidor no aceptó los datos capturados"
            else -> "el servidor rechazó el cambio"
        }
    }
}
