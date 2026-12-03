package com.arete.app.data.model

import com.arete.app.data.local.entity.PendingOperationEntity
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/**
 * HU-43: estado de sincronización de un registro capturado en este celular (RF-14).
 * [urgency] ordena qué se muestra cuando un animal tiene varios registros: un rechazo pide
 * acción y no debe quedar tapado por un pendiente o un sincronizado.
 */
enum class SyncState(val urgency: Int) { PENDING(1), SYNCED(0), REJECTED(2) }

/** [record] dice qué no se pudo enviar cuando no es la ficha misma: "el pesaje" o "el parto". */
data class SyncBadge(val state: SyncState, val reason: String? = null, val record: String? = null) {
    val label: String get() = when (state) {
        SyncState.PENDING -> "Pendiente de sincronizar"
        SyncState.SYNCED -> "Sincronizado"
        SyncState.REJECTED -> "No se pudo enviar" + (record?.let { " $it" } ?: "") + (reason?.let { ": $it" } ?: "")
    }
}

/** Cuánto tiempo se muestra "Sincronizado" después de que el servidor aceptó el cambio. */
val SyncedBadgeWindow: Duration = Duration.ofHours(24)

/**
 * Estado de cada animal según lo capturado para él en este celular.
 *
 * Cada registro (el alta o edición del animal, cada pesaje, cada parto) vale por su última
 * operación, en orden de captura. [animalOf] dice a qué animal pertenece cada registro; por
 * defecto, al de su propio id. Si un animal tiene varios registros con marca, se muestra el más
 * urgente (ver [SyncState.urgency]). Un registro sincronizado hace más de [SyncedBadgeWindow]
 * no lleva marca.
 */
fun syncBadges(operations: List<PendingOperationEntity>, now: Instant,
               animalOf: (PendingOperationEntity) -> String? = { it.entityId }): Map<String, SyncBadge> =
    operations.groupBy { it.entityName to it.entityId }.values.mapNotNull { ops ->
        val last = ops.maxBy { it.sequence }
        val animalId = animalOf(last) ?: return@mapNotNull null
        badgeOf(last, now)?.let { animalId to it }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, badges) -> badges.maxBy { it.state.urgency } }

private fun badgeOf(last: PendingOperationEntity, now: Instant): SyncBadge? = when (last.status) {
    PendingOperationEntity.STATUS_PENDING -> SyncBadge(SyncState.PENDING)
    PendingOperationEntity.STATUS_REJECTED, PendingOperationEntity.STATUS_CONFLICT ->
        SyncBadge(SyncState.REJECTED, rejectionReason(last), recordName(last.entityName))
    PendingOperationEntity.STATUS_SYNCED -> {
        // Filas anteriores a la v4 no tienen hora de respuesta: se usa la de captura.
        val accepted = last.resolvedAt?.let(Instant::ofEpochMilli)
            ?: runCatching { OffsetDateTime.parse(last.capturedAt).toInstant() }.getOrNull()
        if (accepted != null && Duration.between(accepted, now) <= SyncedBadgeWindow) SyncBadge(SyncState.SYNCED) else null
    }
    else -> null
}

private fun recordName(entityName: String): String? = when (entityName) {
    "pesaje" -> "el pesaje"
    "parto" -> "el parto"
    else -> null
}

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
