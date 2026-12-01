package com.arete.app.alerts

import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** Lecturas de la API que alimentan los avisos (HU-39). Todas existen en main; no se agrega ninguna. */
interface AlertApiService {
    /** HU-37: gestaciones abiertas con su ventana de parto (v_partos_esperados). */
    @GET("ranchos/{ranchId}/partos-esperados")
    suspend fun expectedBirths(@Path("ranchId") ranchId: String): List<ExpectedBirthDto>

    /** HU-18: animales del rancho; las crías por destetar son las activas en cria_lactante. */
    @GET("ranchos/{ranchId}/animales")
    suspend fun animals(@Path("ranchId") ranchId: String, @Query("pagina") page: Int,
        @Query("tamano") pageSize: Int = 1000, @Query("situacion") situation: String = "activo",
        @Query("categoria") category: String = "cria_lactante"): AlertAnimalPageDto

    /** HU-41: la fila de parametros_rancho (días de aviso, días de destete y zona) llega por el pull. */
    @GET("sync/pull")
    suspend fun pull(@Query("rancho_id") ranchId: String, @Query("desde") since: Long): AlertPullDto
}

data class ExpectedBirthDto(
    @SerializedName("evento_id") val eventId: String,
    @SerializedName("hembra_id") val eweId: String,
    @SerializedName("folio") val folio: String,
    @SerializedName("fpp_desde") val windowStart: String,
    @SerializedName("fpp_hasta") val windowEnd: String
)

data class AlertAnimalPageDto(
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("total") val total: Int,
    @SerializedName("pagina") val page: Int,
    @SerializedName("items") val items: List<AlertAnimalDto>
)

data class AlertAnimalDto(
    @SerializedName("id") val id: String,
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("folio") val folio: String,
    @SerializedName("categoria") val category: String,
    @SerializedName("situacion") val situation: String?,
    @SerializedName("fecha_nacimiento") val birthDate: String?,
    @SerializedName("es_externo") val isExternal: Boolean
)

data class AlertPullDto(
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("hasta") val until: Long,
    @SerializedName("hay_mas") val hasMore: Boolean,
    @SerializedName("tablas") val tables: Map<String, List<JsonObject>>?
)
