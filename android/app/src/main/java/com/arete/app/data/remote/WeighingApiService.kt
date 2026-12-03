package com.arete.app.data.remote

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path

/** HU-33: registro de pesajes. El cuerpo es el mismo que se encola sin señal (HU-41). */
interface WeighingApiService {
    @POST("ranchos/{ranchId}/pesajes")
    suspend fun create(@Path("ranchId") ranchId: String, @Body body: JsonObject): Response<WeighingResponseDto>
}

data class WeighingResponseDto(
    @SerializedName("id") val id: String,
    @SerializedName("animal_id") val animalId: String,
    @SerializedName("tipo") val type: String,
    @SerializedName("advertencias") val warnings: List<String>?
)
