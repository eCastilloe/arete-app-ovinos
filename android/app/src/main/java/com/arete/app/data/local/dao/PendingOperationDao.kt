package com.arete.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.arete.app.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingOperationDao {

    @Insert
    suspend fun insert(operation: PendingOperationEntity)

    /** Siguientes operaciones pendientes del usuario, en el orden en que se capturaron. */
    @Query("SELECT * FROM pending_operations WHERE status = 'pending' AND userId = :userId ORDER BY sequence ASC LIMIT :limit")
    suspend fun nextBatch(userId: String, limit: Int): List<PendingOperationEntity>

    /** Pendientes del usuario: en un celular compartido cada sesión ve solo su propia cola. */
    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'pending' AND userId = :userId")
    fun observePendingCount(userId: String): Flow<Int>

    /** Lo que el usuario capturó en ese rancho y aún no llega al servidor, en orden de captura. */
    @Query("""SELECT * FROM pending_operations
               WHERE status = 'pending' AND userId = :userId AND ranchId = :ranchId AND entityName = :entityName
               ORDER BY sequence ASC""")
    suspend fun pendingFor(userId: String, ranchId: String, entityName: String): List<PendingOperationEntity>

    /** HU-43: todo lo capturado por el usuario en ese rancho (pendiente, sincronizado o rechazado). */
    @Query("""SELECT * FROM pending_operations
               WHERE userId = :userId AND ranchId = :ranchId AND entityName = :entityName
               ORDER BY sequence ASC""")
    suspend fun allFor(userId: String, ranchId: String, entityName: String): List<PendingOperationEntity>

    /** Igual que [allFor], pero avisa cada vez que la cola cambia (al encolar o al sincronizar). */
    @Query("""SELECT * FROM pending_operations
               WHERE userId = :userId AND ranchId = :ranchId AND entityName = :entityName
               ORDER BY sequence ASC""")
    fun observeFor(userId: String, ranchId: String, entityName: String): Flow<List<PendingOperationEntity>>

    @Query("""UPDATE pending_operations
                 SET status = :status, resultCode = :code, resultDetail = :detail, serverVersion = :version,
                     resolvedAt = CAST(strftime('%s', 'now') AS INTEGER) * 1000
               WHERE opId = :opId""")
    suspend fun saveResult(opId: String, status: String, code: String?, detail: String?, version: Int?)
}
