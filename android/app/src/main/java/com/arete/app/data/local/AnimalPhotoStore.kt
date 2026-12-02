package com.arete.app.data.local

import android.content.Context
import androidx.core.content.edit
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import com.arete.app.data.model.BirthPhoto
import com.arete.app.data.model.MAX_BIRTH_PHOTO_BYTES
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/** Keeps selected photos private to this installation until an API upload is implemented. */
class AnimalPhotoStore(private val context: Context) {
    fun cameraUri(): Uri {
        val directory = File(context.cacheDir, "animal-camera").apply { mkdirs() }
        return FileProvider.getUriForFile(context, "${context.packageName}.animalphotos",
            File.createTempFile("capture-", ".jpg", directory))
    }

    fun import(uri: Uri): String {
        val oriented = decodeOriented(uri)
        try {
            val result = File(photoDirectory(), "${UUID.randomUUID()}.jpg")
            try {
                result.outputStream().use { if (!oriented.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw IOException("No se pudo guardar la foto.") }
            } catch (e: Exception) { result.delete(); throw e }
            return result.path
        } finally {
            oriented.recycle()
        }
    }

    /**
     * HU-25 · CA-N01.3: la foto del parto se guarda ya comprimida a [maxBytes] o menos, con su
     * SHA-256, que es lo que pide la API al registrar el parto (HU-26).
     */
    fun importBirthPhoto(uri: Uri, maxBytes: Int = MAX_BIRTH_PHOTO_BYTES): BirthPhoto = try {
        compressBirthPhoto(uri, maxBytes)
    } catch (e: OutOfMemoryError) {
        // Con el decode a 1600 px es poco probable, pero en un celular de 2 GB no debe cerrar la app.
        throw IOException("La foto es demasiado grande para este celular. Toma otra.")
    } finally {
        // La captura de la cámara ya se copió comprimida a animal-photos/; el temporal sobra.
        File(context.cacheDir, "animal-camera").listFiles()?.forEach { it.delete() }
    }

    /** Borra una foto de parto que ya no se usa. Solo toca las que creó importBirthPhoto. */
    fun discardBirthPhoto(path: String) {
        val file = File(path)
        if (file.parentFile?.canonicalPath == photoDirectory().canonicalPath && file.name.startsWith("parto-")) file.delete()
    }

    private fun compressBirthPhoto(uri: Uri, maxBytes: Int): BirthPhoto {
        val oriented = decodeOriented(uri)
        try {
            val bytes = PhotoCompression.compressToLimit(maxBytes) { side, quality ->
                val scale = minOf(1f, side.toFloat() / maxOf(oriented.width, oriented.height))
                val scaled = if (scale < 1f) Bitmap.createScaledBitmap(oriented,
                    maxOf(1, (oriented.width * scale).toInt()), maxOf(1, (oriented.height * scale).toInt()), true) else oriented
                try {
                    ByteArrayOutputStream().use { out ->
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw IOException("No se pudo guardar la foto.")
                        out.toByteArray()
                    }
                } finally { if (scaled !== oriented) scaled.recycle() }
            }
            val result = File(photoDirectory(), "parto-${UUID.randomUUID()}.jpg")
            try { result.writeBytes(bytes) } catch (e: Exception) { result.delete(); throw e }
            return BirthPhoto(result.path, bytes.size, PhotoCompression.sha256(bytes))
        } finally {
            oriented.recycle()
        }
    }

    // animal-photos/ está fuera de los respaldos (backup_rules y data_extraction_rules).
    private fun photoDirectory() = File(context.filesDir, "animal-photos").apply { mkdirs() }

    /** Lee la foto (hasta 25 MB), la reduce a 1600 px como máximo y la endereza según su EXIF. */
    private fun decodeOriented(uri: Uri): Bitmap {
        val temporary = File.createTempFile("animal-import-", ".img", context.cacheDir)
        var bitmap: Bitmap? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > 25 * 1024 * 1024) throw IOException("La foto supera 25 MB.")
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IOException("No se pudo abrir la foto.")
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temporary.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Selecciona una imagen válida.")
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1600) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            bitmap = BitmapFactory.decodeFile(temporary.path, options) ?: throw IOException("No se pudo leer la foto.")
            val orientation = runCatching { ExifInterface(temporary.path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val matrix = Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
                }
            }
            val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (oriented !== bitmap) bitmap.recycle()
            return oriented
        } catch (e: Exception) {
            bitmap?.recycle()
            throw e
        } finally {
            temporary.delete()
        }
    }
    private val associations = context.getSharedPreferences("animal_photos", android.content.Context.MODE_PRIVATE)
    fun find(ranchId: String, animalId: String): String? = associations.getString("$ranchId/$animalId", null)?.takeIf { File(it).isFile }
    fun associate(ranchId: String, animalId: String, path: String?) {
        associations.edit {
            if (path == null) remove("$ranchId/$animalId") else putString("$ranchId/$animalId", path)
        }
    }
}
