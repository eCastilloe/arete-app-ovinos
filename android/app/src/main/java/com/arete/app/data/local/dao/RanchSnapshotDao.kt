package com.arete.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.arete.app.data.local.entity.RanchSnapshotEntity

@Dao
interface RanchSnapshotDao {
    /** Una descarga completa reemplaza la anterior del mismo usuario y rancho. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(snapshot: RanchSnapshotEntity)

    @Query("SELECT * FROM ranch_snapshots WHERE userId = :userId AND ranchId = :ranchId")
    suspend fun find(userId: String, ranchId: String): RanchSnapshotEntity?
}
