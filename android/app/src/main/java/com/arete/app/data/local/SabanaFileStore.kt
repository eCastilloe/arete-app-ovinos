package com.arete.app.data.local

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.arete.app.data.model.SabanaContext
import com.arete.app.data.model.SabanaReady
import com.arete.app.data.repository.SabanaAccessException
import java.io.File
import java.util.UUID

/** El sistema pide al usuario dónde guardar; compartir concede solo lectura a un archivo. */
class SabanaFileStore(private val context: Context, private val currentContext: suspend () -> SabanaContext?) {
    suspend fun ensureCurrent(ready: SabanaReady) {
        val current = currentContext()
        if (current == null || !current.canExport || current.sessionKey != ready.context.sessionKey ||
            current.ranchId != ready.context.ranchId || current.isDemo != ready.document.isDemo) throw SabanaAccessException()
        require(ready.document.bytes.size in 4..20_000_000) { "El archivo está vacío o es demasiado grande." }
        require(ready.document.bytes[0] == 0x50.toByte() && ready.document.bytes[1] == 0x4b.toByte()) { "El archivo no tiene formato Excel." }
        // Letras con acento y ñ son válidas: el nombre lleva el rancho (CA-13.5).
        require(ready.document.fileName.matches(Regex("[\\p{L}\\p{N}_ .-]{1,150}\\.xlsx")) &&
            !ready.document.fileName.contains("..")) { "El nombre del archivo no es válido." }
    }

    suspend fun save(ready: SabanaReady, destination: Uri) {
        ensureCurrent(ready)
        // destination proviene exclusivamente de ACTION_CREATE_DOCUMENT elegido por el usuario.
        require(destination.scheme == "content")
        context.contentResolver.openOutputStream(destination, "wt")?.use { it.write(ready.document.bytes) }
            ?: error("No se pudo guardar el archivo en ese lugar.")
    }

    suspend fun shareIntent(ready: SabanaReady): Intent {
        ensureCurrent(ready)
        val directory = File(context.cacheDir, "sabana-exports").apply { mkdirs() }
        // Quitar copias antiguas únicamente dentro del directorio de exportaciones de esta app.
        directory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000 }?.forEach { it.deleteRecursively() }
        // Una carpeta por exportación: el archivo conserva su nombre al compartirlo por WhatsApp o correo.
        val folder = File(directory, UUID.randomUUID().toString()).apply { mkdirs() }
        val file = File(folder, ready.document.fileName)
        file.writeBytes(ready.document.bytes)
        try { ensureCurrent(ready) } catch (e: Exception) { folder.deleteRecursively(); throw e }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.sabanaexports", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(ready.document.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    companion object { const val MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" }
}
