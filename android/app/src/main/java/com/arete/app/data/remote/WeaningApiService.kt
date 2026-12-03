package com.arete.app.data.remote

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path

/** HU-33: confirmar destete. El cuerpo es el mismo que se encola sin señal (HU-41). */
interface WeaningApiService {
    @POST("ranchos/{ranchId}/destetes")
    suspend fun create(@Path("ranchId") ranchId: String, @Body body: JsonObject): Response<WeaningResponseDto>
}

data class WeaningResponseDto(
    @SerializedName("id") val id: String,
    @SerializedName("cria_id") val lambId: String,
    @SerializedName("madre_en_mantenimiento") val motherInMaintenance: Boolean = false
)
