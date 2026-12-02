package com.arete.app.data.repository

import android.content.Context
import com.arete.app.data.local.PhotoCompression
import com.arete.app.data.remote.ApiErrorDto
import com.arete.app.data.remote.BirthApiService
import com.arete.app.data.remote.PhotoSignRequest
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/** Foto de un parto cuyo hash ya registró el servidor y cuyos bytes faltan por subir. */
data class PendingBirthPhoto(val photoId: String, val birthId: String, val userId: String,
                             val path: String, val sha256: String, val sizeBytes: Int)

interface PendingBirthPhotoStore {
    fun all(): List<PendingBirthPhoto>
    fun add(photo: PendingBirthPhoto)
    fun remove(photoId: String)
}

/** En SharedPreferences, fuera de los respaldos (backup_rules y data_extraction_rules). */
class PreferencesPendingBirthPhotoStore(context: Context) : PendingBirthPhotoStore {
    private val preferences = context.applicationContext.getSharedPreferences("fotos_parto_pendientes", Context.MODE_PRIVATE)
    private val type = object : TypeToken<List<PendingBirthPhoto>>() {}.type
    @Synchronized override fun all(): List<PendingBirthPhoto> =
        runCatching { Gson().fromJson<List<PendingBirthPhoto>>(preferences.getString(KEY, null), type) }.getOrNull().orEmpty()
    @Synchronized override fun add(photo: PendingBirthPhoto) = write(all().filterNot { it.photoId == photo.photoId } + photo)
    @Synchronized override fun remove(photoId: String) = write(all().filterNot { it.photoId == photoId })
    private fun write(photos: List<PendingBirthPhoto>) { preferences.edit().putString(KEY, Gson().toJson(photos)).apply() }
    private companion object { const val KEY = "fotos" }
}

/**
 * HU-26 · Sube la foto del parto con URL firmada (HU-05): firma → PUT directo al bucket → confirmar.
 * El servidor ya tiene el hash desde que se guardó el parto, así que la foto se puede subir después:
 * si falla, queda pendiente y se reintenta sola (al terminar el envío de la cola, con red).
 */
class BirthPhotoUploader(
    private val api: BirthApiService,
    private val store: PendingBirthPhotoStore,
    /** PUT a la URL firmada, sin la sesión de la API. Regresa el código HTTP. */
    private val put: suspend (url: String, headers: Map<String, String>, bytes: ByteArray) -> Int,
    private val readBytes: (String) -> ByteArray? = { path -> File(path).takeIf { it.isFile }?.readBytes() }
) {
    /** true cuando la foto quedó 'subida'. Si no, queda guardada para reintentar. */
    suspend fun upload(photo: PendingBirthPhoto): Boolean {
        store.add(photo)
        return try {
            when (attempt(photo)) {
                Outcome.UPLOADED -> { store.remove(photo.photoId); true }
                Outcome.LOST -> { store.remove(photo.photoId); false }
                Outcome.RETRY -> false
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) { false }
    }

    /** Guarda la foto como pendiente sin intentar subirla (el parto sigue en la cola del celular). */
    fun remember(photo: PendingBirthPhoto) = store.add(photo)

    /** Reintenta las fotos pendientes de quien tiene la sesión abierta. */
    suspend fun uploadPending(userId: String) {
        store.all().filter { it.userId == userId }.forEach { upload(it) }
    }

    private enum class Outcome { UPLOADED, RETRY, LOST }

    private suspend fun attempt(photo: PendingBirthPhoto): Outcome {
        val sign = api.signUpload(PhotoSignRequest(photo.photoId, "parto", photo.birthId, photo.sha256, MIME, photo.sizeBytes))
        if (!sign.isSuccessful) {
            return when (errorCode(sign.errorBody()?.string())) {
                "FOTO_YA_SUBIDA" -> Outcome.UPLOADED
                "FOTO_YA_RECIBIDA" -> confirm(photo)        // llegó, pero la respuesta se perdió
                "FOTO_NO_COINCIDE" -> Outcome.LOST          // el servidor tiene otro hash: no se puede reemplazar
                // 404: el parto sigue en la cola del celular. 401/5xx: sesión o servidor; se reintenta.
                else -> Outcome.RETRY
            }
        }
        val signed = sign.body() ?: return Outcome.RETRY
        // Se suben exactamente los bytes cuyo hash quedó registrado; si el archivo cambió o se perdió, no hay qué subir.
        val bytes = readBytes(photo.path)?.takeIf { PhotoCompression.sha256(it) == photo.sha256 } ?: return Outcome.LOST
        val code = put(signed.uploadUrl, signed.headers.orEmpty(), bytes)
        // 400/409: el objeto ya existe (un PUT anterior sí llegó); lo que sigue es confirmar.
        if (code !in 200..299 && code != 400 && code != 409) return Outcome.RETRY
        return confirm(photo)
    }

    private suspend fun confirm(photo: PendingBirthPhoto): Outcome {
        val confirmed = api.confirmUpload(photo.photoId)
        return if (confirmed.isSuccessful && confirmed.body()?.uploadState == "subida") Outcome.UPLOADED else Outcome.RETRY
    }

    private fun errorCode(body: String?): String? = runCatching { Gson().fromJson(body, ApiErrorDto::class.java)?.code }.getOrNull()

    companion object { const val MIME = "image/jpeg" }
}
