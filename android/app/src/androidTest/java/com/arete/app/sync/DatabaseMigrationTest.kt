package com.arete.app.sync

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.data.local.AppDatabase
import com.arete.app.data.local.entity.RanchSnapshotEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * HU-42 y HU-43: al actualizar la app, la copia del rancho y la hora de respuesta del servidor se
 * agregan sin perder lo capturado sin señal.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migracion-2-3.db"

    @After fun cleanup() { context.deleteDatabase(name) }

    @Test fun version2QueueSurvivesAndSnapshotTableWorks() = runBlocking {
        context.deleteDatabase(name)
        // Esquema exacto de la versión 2 (la que publicó la parte 1 de HU-42).
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            db.execSQL("""CREATE TABLE IF NOT EXISTS `pending_operations` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `opId` TEXT NOT NULL, `ranchId` TEXT NOT NULL, `userId` TEXT NOT NULL, `entityName` TEXT NOT NULL,
                `entityId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `payload` TEXT NOT NULL, `baseVersion` INTEGER,
                `capturedAt` TEXT NOT NULL, `status` TEXT NOT NULL, `resultCode` TEXT, `resultDetail` TEXT, `serverVersion` INTEGER)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_operations_status` ON `pending_operations` (`status`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_pending_operations_opId` ON `pending_operations` (`opId`)")
            db.execSQL("""INSERT INTO pending_operations (opId, ranchId, userId, entityName, entityId, operationType, payload, capturedAt, status)
                VALUES ('op-1', 'ranch-1', 'user-1', 'animal', 'a-1', 'crear', '{"folio":"A1"}', '2026-12-01T10:00:00-06:00', 'pending')""")
            db.version = 2
        }

        // Sin destrucción: si la migración no coincide con las entidades, Room falla aquí.
        val database = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4).build()
        try {
            val queued = database.pendingOperationDao().pendingFor("user-1", "ranch-1", "animal")
            assertEquals(listOf("op-1"), queued.map { it.opId })
            assertNull(queued.single().resolvedAt)
            database.pendingOperationDao().saveResult("op-1", "synced", null, null, 1)
            assertNotNull(database.pendingOperationDao().allFor("user-1", "ranch-1", "animal").single().resolvedAt)
            database.ranchSnapshotDao().save(RanchSnapshotEntity("user-1", "ranch-1", "Rancho", true, "[]", "[]", 1L))
            assertEquals("Rancho", database.ranchSnapshotDao().find("user-1", "ranch-1")?.ranchName)
        } finally {
            database.close()
        }
    }
}
