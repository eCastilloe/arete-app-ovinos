package com.arete.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.arete.app.data.local.dao.PendingOperationDao
import com.arete.app.data.local.dao.RanchSnapshotDao
import com.arete.app.data.local.entity.PendingOperationEntity
import com.arete.app.data.local.entity.RanchSnapshotEntity

@Database(
    entities = [PendingOperationEntity::class, RanchSnapshotEntity::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun pendingOperationDao(): PendingOperationDao
    abstract fun ranchSnapshotDao(): RanchSnapshotDao

    companion object {
        /** v3 agrega la copia del rancho sin tocar la cola: lo capturado sin señal no se pierde. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `ranch_snapshots` (
                    `userId` TEXT NOT NULL, `ranchId` TEXT NOT NULL, `ranchName` TEXT NOT NULL,
                    `canEdit` INTEGER NOT NULL, `breedsJson` TEXT NOT NULL, `animalsJson` TEXT NOT NULL,
                    `savedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `ranchId`))""")
            }
        }
    }
}
