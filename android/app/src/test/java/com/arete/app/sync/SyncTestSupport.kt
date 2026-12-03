package com.arete.app.sync

import com.arete.app.auth.MemorySessions
import com.arete.app.auth.testSession
import com.arete.app.data.local.dao.PendingOperationDao
import com.arete.app.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Cola en memoria con el mismo comportamiento que las consultas de Room. */
class MemoryPendingOperations : PendingOperationDao {
    val rows = MutableStateFlow<List<PendingOperationEntity>>(emptyList())
    override suspend fun insert(operation: PendingOperationEntity) {
        check(rows.value.none { it.opId == operation.opId })
        rows.value = rows.value + operation.copy(sequence = rows.value.size + 1L)
    }
    override suspend fun nextBatch(userId: String, limit: Int) = rows.value
        .filter { it.status == PendingOperationEntity.STATUS_PENDING && it.userId == userId }
        .sortedBy { it.sequence }.take(limit)
    override fun observePendingCount(userId: String): Flow<Int> =
        rows.map { list -> list.count { it.status == PendingOperationEntity.STATUS_PENDING && it.userId == userId } }
    override suspend fun pendingFor(userId: String, ranchId: String, entityName: String) = rows.value
        .filter { it.status == PendingOperationEntity.STATUS_PENDING && it.userId == userId &&
            it.ranchId == ranchId && it.entityName == entityName }
        .sortedBy { it.sequence }
    override suspend fun allFor(userId: String, ranchId: String, entityName: String) = rows.value
        .filter { it.userId == userId && it.ranchId == ranchId && it.entityName == entityName }
        .sortedBy { it.sequence }
    override fun observeFor(userId: String, ranchId: String, entityName: String): Flow<List<PendingOperationEntity>> =
        rows.map { list -> list.filter { it.userId == userId && it.ranchId == ranchId && it.entityName == entityName }
            .sortedBy { it.sequence } }
    override suspend fun saveResult(opId: String, status: String, code: String?, detail: String?, version: Int?) {
        rows.value = rows.value.map { if (it.opId == opId) it.copy(status = status, resultCode = code, resultDetail = detail, serverVersion = version,
            resolvedAt = System.currentTimeMillis()) else it }
    }
    fun byOp(opId: String) = rows.value.single { it.opId == opId }
}

fun userSessions(userId: String = "user-1", demo: Boolean = false) =
    MemorySessions(testSession().copy(userId = userId, isDemo = demo))

fun pending(opId: String, userId: String = "user-1", payload: String = "{\"folio\":\"A1\",\"siniiga\":null}") = PendingOperationEntity(
    opId = opId, ranchId = "ranch-1", userId = userId, entityName = "animal", entityId = "id-$opId",
    operationType = "crear", payload = payload, capturedAt = "2026-11-28T06:15:00-06:00")
