package com.arete.app.data.remote

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST

/** Contrato de HU-41 (docs/hu41_sync_api.md). */
data class SyncOperationDto(
    @SerializedName("op_id") val opId: String,
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("entidad") val entity: String,
    @SerializedName("entidad_id") val entityId: String,
    @SerializedName("tipo") val type: String,
    @SerializedName("version_base") val baseVersion: Int?,
    @SerializedName("capturado_en") val capturedAt: String,
    @SerializedName("payload") val payload: JsonElement
)

data class SyncPushRequest(
    @SerializedName("dispositivo_id") val deviceId: String,
    @SerializedName("modelo") val model: String?,
    @SerializedName("version_app") val appVersion: String?,
    @SerializedName("operaciones") val operations: List<SyncOperationDto>
)

data class SyncResultDto(
    @SerializedName("op_id") val opId: String,
    @SerializedName("estado") val state: String,        // aplicada, rechazada o conflicto
    @SerializedName("codigo") val code: String? = null,
    @SerializedName("detalle") val detail: String? = null,
    @SerializedName("version") val version: Int? = null,
    @SerializedName("repetida") val repeated: Boolean = false
)

data class SyncPushResponse(@SerializedName("resultados") val results: List<SyncResultDto>)

interface SyncApiService {
    companion object {
        // Un null explícito en el payload significa "borrar este dato" (igual que el PATCH en línea).
        fun converterFactory(): GsonConverterFactory = GsonConverterFactory.create(GsonBuilder().serializeNulls().create())
    }

    @POST("sync/push")
    suspend fun push(@Body request: SyncPushRequest): Response<SyncPushResponse>
}
