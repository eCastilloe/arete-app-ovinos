package com.arete.app.data.remote

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/** HU-26: registro del parto (HU-24) y subida de su foto con URL firmada (HU-05). */
interface BirthApiService {
    @POST("ranchos/{ranchId}/partos")
    suspend fun create(@Path("ranchId") ranchId: String, @Body birth: JsonObject): Response<BirthDto>

    @GET("partos/{id}")
    suspend fun birth(@Path("id") id: String): Response<BirthDto>

    @POST("fotos/firma")
    suspend fun signUpload(@Body request: PhotoSignRequest): Response<PhotoSignDto>

    @POST("fotos/{id}/confirmar")
    suspend fun confirmUpload(@Path("id") photoId: String): Response<PhotoStateDto>
}

/** PartoSalida de la API. */
data class BirthDto(
    @SerializedName("id") val id: String,
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("madre_id") val motherId: String,
    @SerializedName("madre_folio") val motherFolio: String,
    @SerializedName("fecha_parto") val date: String,
    @SerializedName("tipo_parto") val birthType: String,
    @SerializedName("crias_nacidas") val bornCount: Int,
    @SerializedName("crias_vivas") val liveCount: Int,
    @SerializedName("bloqueado") val locked: Boolean,
    @SerializedName("evento_reproductivo_id") val breedingEventId: String?,
    @SerializedName("crias") val lambs: List<BirthLambDto>?,
    @SerializedName("fotos") val photos: List<BirthPhotoDto>?
)

data class BirthLambDto(
    @SerializedName("orden") val order: Int,
    @SerializedName("nacio_vivo") val alive: Boolean,
    @SerializedName("folio") val folio: String?
)

data class BirthPhotoDto(
    @SerializedName("id") val id: String,
    @SerializedName("estado_subida") val uploadState: String
)

data class PhotoSignRequest(
    @SerializedName("foto_id") val photoId: String,
    @SerializedName("entidad") val entity: String,
    @SerializedName("entidad_id") val entityId: String,
    @SerializedName("sha256") val sha256: String,
    @SerializedName("mime") val mime: String,
    @SerializedName("tamano_bytes") val sizeBytes: Int
)

data class PhotoSignDto(
    @SerializedName("foto_id") val photoId: String,
    @SerializedName("url_subida") val uploadUrl: String,
    @SerializedName("encabezados") val headers: Map<String, String>?
)

data class PhotoStateDto(
    @SerializedName("foto_id") val photoId: String,
    @SerializedName("estado_subida") val uploadState: String
)

/** Forma de los 409/422 de la API: {"codigo": "OV002", "detalle": "...", "campo": "..."}. */
data class ApiErrorDto(
    @SerializedName("codigo") val code: String?,
    @SerializedName("detalle") val detail: String?,
    @SerializedName("campo") val field: String?
)
