package com.arete.app.data.remote

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** HU-37: empadres y diagnóstico de preñez. */
interface BreedingApiService {
    @POST("ranchos/{ranchId}/empadres")
    suspend fun create(@Path("ranchId") ranchId: String, @Body body: JsonObject): Response<List<BreedingEventDto>>

    @GET("ranchos/{ranchId}/empadres")
    suspend fun list(@Path("ranchId") ranchId: String, @Query("pagina") page: Int,
        @Query("tamano") pageSize: Int = PAGE_SIZE): Response<List<BreedingEventDto>>

    @PATCH("empadres/{id}/diagnostico")
    suspend fun diagnose(@Path("id") eventId: String, @Body body: JsonObject): Response<BreedingEventDto>

    companion object { const val PAGE_SIZE = 500 }
}

/** EventoSalida de la API. */
data class BreedingEventDto(
    @SerializedName("id") val id: String,
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("hembra_id") val femaleId: String,
    @SerializedName("hembra_folio") val folio: String,
    @SerializedName("metodo") val method: String,
    @SerializedName("fecha_inicio") val startDate: String,
    @SerializedName("fecha_fin") val endDate: String?,
    @SerializedName("prenez_estado") val status: String,
    @SerializedName("fpp_desde") val windowStart: String,
    @SerializedName("fpp_hasta") val windowEnd: String,
    @SerializedName("resultado") val result: String
)
