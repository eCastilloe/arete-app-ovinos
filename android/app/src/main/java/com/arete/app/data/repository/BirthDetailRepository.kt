package com.arete.app.data.repository

import com.arete.app.data.model.*
import com.arete.app.data.remote.ApiErrorDto
import com.arete.app.data.remote.BirthApiService
import com.arete.app.data.remote.BirthDto
import com.google.gson.Gson
import retrofit2.Response
import java.time.LocalDate

/** HU-27 · Detalle del parto guardado y su foto. */
interface BirthDetailRepository {
    suspend fun loadBirth(birthId: String): BirthDetail
    suspend fun loadPhoto(detail: BirthDetail): BirthDetailPhoto
}

class BirthDetailException(val explanation: String, val notFound: Boolean = false) : Exception(explanation)

/**
 * Lee GET /partos/{id} (HU-24). La API ya revisa el rancho con RLS; aquí además se descarta un parto
 * que no sea del rancho activo (HU-14). La foto se ve con una URL firmada de 5 minutos (HU-05) que se
 * pide cada vez y no se guarda; mientras la foto no se sube se muestra la copia del celular (HU-26).
 */
class RemoteBirthDetailRepository(
    private val api: BirthApiService,
    private val activeRanchId: suspend () -> String?,
    /** GET a la URL firmada, sin la sesión de la API. */
    private val download: suspend (url: String) -> ByteArray,
    private val localPhoto: (photoId: String) -> String? = { null }
) : BirthDetailRepository {
    override suspend fun loadBirth(birthId: String): BirthDetail {
        val ranchId = activeRanchId() ?: throw BirthDetailException("No tienes un rancho activo.")
        val response = api.birth(birthId)
        if (response.code() == 403 || response.code() == 404) throw notFound()
        if (!response.isSuccessful) throw BirthDetailException("No pudimos consultar el parto. Intenta de nuevo.")
        val dto = response.body() ?: throw BirthDetailException("No pudimos consultar el parto. Intenta de nuevo.")
        if (dto.id != birthId || dto.ranchId != ranchId) throw notFound()
        return dto.toDetail()
    }

    override suspend fun loadPhoto(detail: BirthDetail): BirthDetailPhoto {
        val photoId = detail.photoIds.firstOrNull() ?: return BirthDetailPhoto.None
        val response = api.photoUrl(photoId)
        if (response.isSuccessful) {
            val url = response.body()?.url ?: throw BirthDetailException("No pudimos cargar la foto.")
            return BirthDetailPhoto.Remote(download(url))
        }
        if (response.code() == 409 && code(response) == "FOTO_PENDIENTE") return BirthDetailPhoto.Pending(localPhoto(photoId))
        throw BirthDetailException("No pudimos cargar la foto.")
    }

    private fun code(response: Response<*>): String? =
        runCatching { Gson().fromJson(response.errorBody()?.string(), ApiErrorDto::class.java)?.code }.getOrNull()

    private fun notFound() = BirthDetailException("No encontramos este parto en el rancho activo.", notFound = true)
}

internal fun BirthDto.toDetail() = BirthDetail(
    id = id, ranchId = ranchId, motherId = motherId, motherFolio = motherFolio, date = LocalDate.parse(date),
    bornCount = bornCount, liveCount = liveCount, status = BirthStatus.from(status), lateRegistration = lateRegistration,
    lambs = lambs.orEmpty().sortedBy { it.order }.map {
        BirthDetailLamb(it.order, if (it.sex == "M") AnimalSex.MALE else AnimalSex.FEMALE, it.alive, it.weightKg, it.lambId, it.folio)
    },
    photoIds = photos.orEmpty().map { it.id }
)
