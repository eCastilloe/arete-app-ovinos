package com.arete.app.data.local

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.arete.app.data.model.SabanaContext
import com.arete.app.data.model.SabanaDocument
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
        ready.document.validate()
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
        removeExpiredCopies(directory)
        // Una carpeta por entrega evita colisiones sin cambiar el nombre que recibe WhatsApp/correo.
        val exportDirectory = File(directory, UUID.randomUUID().toString()).apply {
            check(mkdir()) { "No se pudo preparar el archivo para compartir." }
        }
        val file = File(exportDirectory, ready.document.fileName)
        return try {
            file.writeBytes(ready.document.bytes)
            ensureCurrent(ready)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.sabanaexports", file)
            Intent(Intent.ACTION_SEND).apply {
                type = MIME
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(ready.document.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            file.delete()
            exportDirectory.delete()
            throw e
        }
    }

    private fun removeExpiredCopies(directory: File) {
        val cutoff = System.currentTimeMillis() - 86_400_000
        directory.listFiles()?.forEach { entry ->
            if (entry.isFile && entry.extension == "xlsx" && entry.lastModified() < cutoff) {
                entry.delete() // Compatibilidad con las copias UUID_nombre de la versión anterior.
            } else if (entry.isDirectory && entry.lastModified() < cutoff &&
                runCatching { UUID.fromString(entry.name).toString() == entry.name }.getOrDefault(false)) {
                val copies = entry.listFiles() ?: return@forEach
                // Solo archivos directos de nuestras carpetas; nunca recorrer rutas externas o subcarpetas.
                if (copies.all { it.isFile && it.lastModified() < cutoff }) {
                    copies.forEach { it.delete() }
                    entry.delete()
                }
            }
        }
    }

    companion object { const val MIME = SabanaDocument.MIME }
}
