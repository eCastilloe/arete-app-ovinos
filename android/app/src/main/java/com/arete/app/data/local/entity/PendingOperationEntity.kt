package com.arete.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Operación capturada en el celular que espera llegar al servidor (HU-42, RF-14, RN-11).
 * Sigue el contrato de POST /sync/push (HU-41, docs/hu41_sync_api.md).
 */
@Entity(tableName = "pending_operations", indices = [Index(value = ["opId"], unique = true), Index("status")])
data class PendingOperationEntity(
    // Orden de captura: el lote se envía en este orden (un animal antes que su pesaje).
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    // op_id: se genera una vez al capturar y es el mismo en cada reintento (idempotencia).
    val opId: String,
    val ranchId: String,
    val userId: String,
    val entityName: String,        // animal, parto, pesaje, destete…
    val entityId: String,          // el id definitivo del registro, generado en el celular
    val operationType: String,     // crear o actualizar
    val payload: String,           // el mismo cuerpo JSON que manda la API en línea
    val baseVersion: Int? = null,  // versión leída antes de editar (control optimista)
    val capturedAt: String,        // ISO 8601 con zona, p. ej. 2026-11-28T06:15:00-06:00
    val status: String = STATUS_PENDING,
    val resultCode: String? = null,
    val resultDetail: String? = null,
    val serverVersion: Int? = null,
    // HU-43: cuándo llegó la respuesta del servidor (ms desde epoch); null mientras sigue pendiente.
    val resolvedAt: Long? = null
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_SYNCED = "synced"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_CONFLICT = "conflict"
    }
}
