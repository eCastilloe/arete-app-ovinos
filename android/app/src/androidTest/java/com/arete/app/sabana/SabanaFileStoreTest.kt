package com.arete.app.sabana

import android.content.Intent
import android.net.Uri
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
        assertArrayEquals(ready.document.bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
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
