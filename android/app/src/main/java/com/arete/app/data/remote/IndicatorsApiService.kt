package com.arete.app.data.remote

import com.arete.app.data.model.IndicatorValue
import com.arete.app.data.model.Indicators
import com.google.gson.annotations.SerializedName
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.time.LocalDate

interface IndicatorsApiService {
    @GET("ranchos/{ranchId}/indicadores")
    suspend fun indicators(
        @Path("ranchId") ranchId: String,
        @Query("desde") from: String,
        @Query("hasta") to: String
    ): IndicatorsDto
}

data class IndicatorDto(
    @SerializedName("valor") val value: Double?,
    @SerializedName("texto") val text: String,
    @SerializedName("numerador") val numerator: Double,
    @SerializedName("denominador") val denominator: Int
) {
    fun toModel() = IndicatorValue(value, text, numerator, denominator)
}

data class IndicatorsDto(
    @SerializedName("rancho_id") val ranchId: String,
    @SerializedName("desde") val from: String,
    @SerializedName("hasta") val to: String,
    @SerializedName("pct_prenez") val pregnancy: IndicatorDto,
    @SerializedName("pct_partos") val calving: IndicatorDto,
    @SerializedName("prolificidad") val prolificacy: IndicatorDto,
    @SerializedName("pct_mortalidad_nac_destete") val mortality: IndicatorDto,
    @SerializedName("peso_promedio_destete_kg") val weaningWeight: IndicatorDto
) {
    fun toModel() = Indicators(ranchId, LocalDate.parse(from), LocalDate.parse(to), pregnancy.toModel(),
        calving.toModel(), prolificacy.toModel(), mortality.toModel(), weaningWeight.toModel())
}
