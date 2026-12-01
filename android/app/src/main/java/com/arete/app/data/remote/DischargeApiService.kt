package com.arete.app.data.remote

import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path

/** HU-21 / PR #32, integrado y publicado en OpenAPI. No DELETE operation. */
data class DischargeRequest(val id: String, val tipo: String, val fecha: String,
    val causa: String? = null, val observaciones: String? = null)
data class DischargeResponse(val id: String, @SerializedName("animal_id") val animalId: String,
    val tipo: String, val fecha: String, val situacion: String,
    @SerializedName("madre_en_mantenimiento") val motherInMaintenance: Boolean = false)
interface DischargeApiService {
    @POST("animales/{id}/baja")
    suspend fun discharge(@Path("id") id: String, @Body body: DischargeRequest): Response<DischargeResponse>
}
