package com.arete.app.sabana

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.data.local.SabanaFileStore
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SabanaFileStoreTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val context = SabanaContext("demo", "Rancho de prueba", "demo", true, true)
    private val ready = SabanaReady(context, SabanaDocument("Sabana_DE_PRUEBA.xlsx", DemoSabanaFile.create(SabanaRequest()), true))
    @Test fun shareUsesOnlyReadGrantAndReadableContentUri() = runBlocking {
        val store = SabanaFileStore(app) { context }
        val intent = store.shareIntent(ready)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(SabanaFileStore.MIME, intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val uri = intent.clipData!!.getItemAt(0).uri
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.sabanaexports", uri.authority)
        // La aplicación receptora lee DISPLAY_NAME; ClipData.label por sí solo no fija el nombre.
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(ready.document.fileName, cursor.getString(0))
        }
        assertArrayEquals(ready.document.bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }
    @Test fun twoSharesKeepTheOriginalNameWithoutOverwritingTheFirstFile() = runBlocking {
        val store = SabanaFileStore(app) { context }
        val first = store.shareIntent(ready).clipData!!.getItemAt(0).uri
        val differentBytes = DemoSabanaFile.create(SabanaRequest(includeInactive = true))
        val second = store.shareIntent(ready.copy(document = ready.document.copy(bytes = differentBytes)))
            .clipData!!.getItemAt(0).uri
        assertNotEquals(first, second)
        for (uri in listOf(first, second)) {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(ready.document.fileName, cursor.getString(0))
            }
        }
        assertArrayEquals(ready.document.bytes, app.contentResolver.openInputStream(first)!!.use { it.readBytes() })
        assertArrayEquals(differentBytes, app.contentResolver.openInputStream(second)!!.use { it.readBytes() })
    }
    @Test fun sharingCleansExpiredLegacyFilesAndExportFoldersButKeepsRecentCopies() = runBlocking {
        val root = File(app.cacheDir, "sabana-exports").apply { mkdirs() }
        val old = System.currentTimeMillis() - 2 * 86_400_000L
        val legacy = File(root, "${UUID.randomUUID()}_Sabana_antigua.xlsx").apply {
            writeBytes(ready.document.bytes); check(setLastModified(old))
        }
        val oldFolder = File(root, UUID.randomUUID().toString()).apply { mkdir() }
        val oldFile = File(oldFolder, ready.document.fileName).apply {
            writeBytes(ready.document.bytes); check(setLastModified(old))
        }
        check(oldFolder.setLastModified(old))
        val recentFolder = File(root, UUID.randomUUID().toString()).apply { mkdir() }
        val recentFile = File(recentFolder, ready.document.fileName).apply { writeBytes(ready.document.bytes) }
        try {
            SabanaFileStore(app) { context }.shareIntent(ready)
            assertFalse(legacy.exists())
            assertFalse(oldFile.exists())
            assertFalse(oldFolder.exists())
            assertTrue(recentFile.exists())
        } finally {
            legacy.delete(); oldFile.delete(); oldFolder.delete()
            recentFile.delete(); recentFolder.delete()
        }
    }
    @Test fun saveWritesActualBytesToChosenContentUri() = runBlocking {
        val file = File(app.cacheDir, "sabana-exports/test-save.xlsx").apply { parentFile!!.mkdirs(); writeText("old") }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.sabanaexports", file)
        try {
            SabanaFileStore(app) { context }.save(ready, uri)
            assertArrayEquals(ready.document.bytes, file.readBytes())
        } finally { file.delete() }
    }
    @Test fun logoutAndPermissionRevocationRejectAlreadyPreparedFile() = runBlocking {
        for (changed in listOf(null, context.copy(canExport = false), context.copy(sessionKey = "another"), context.copy(ranchId = "another"))) {
            try { SabanaFileStore(app) { changed }.shareIntent(ready); fail("Stale file cannot be shared") }
            catch (_: SabanaAccessException) { }
        }
    }
    @Test fun malformedNameAndFileAreRejected() = runBlocking {
        val store = SabanaFileStore(app) { context }
        for (document in listOf(ready.document.copy(fileName = "../other.xlsx"), ready.document.copy(bytes = byteArrayOf(1, 2, 3, 4)))) {
            try { store.shareIntent(ready.copy(document = document)); fail("Invalid file") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
