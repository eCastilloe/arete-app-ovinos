package com.arete.app.data.remote.dto

import com.arete.app.data.model.WeightHistory
import com.arete.app.data.model.WeightPoint
import com.arete.app.data.model.WeightSegment
import com.google.gson.annotations.SerializedName
import java.time.LocalDate

/** Respuesta de GET /animales/{animal_id}/pesos (HU-36). */
data class WeightHistoryDto(
    @SerializedName("animal_id") val animalId: String,
    @SerializedName("folio") val folio: String?,
    @SerializedName("fecha_nacimiento") val birthDate: String?,
    @SerializedName("pesos") val points: List<WeightPointDto>?,
    @SerializedName("tramos") val segments: List<WeightSegmentDto>?,
    @SerializedName("resumen") val summary: WeightSummaryDto?
)

data class WeightPointDto(
    @SerializedName("tipo") val type: String,
    @SerializedName("fecha") val date: String,
    @SerializedName("peso_kg") val weightKg: Double,
    @SerializedName("edad_dias") val ageDays: Int?
)

data class WeightSegmentDto(
    @SerializedName("desde_tipo") val fromType: String,
    @SerializedName("desde_fecha") val fromDate: String,
    @SerializedName("hasta_tipo") val toType: String,
    @SerializedName("hasta_fecha") val toDate: String,
    @SerializedName("dias") val days: Int,
    @SerializedName("ganancia_kg") val gainKg: Double,
    @SerializedName("gdp_kg_dia") val gdpKgPerDay: Double?
)

data class WeightSummaryDto(
    @SerializedName("gdp_nac_destete") val gdpBirthToWeaning: Double?,
    @SerializedName("gdp_destete_150") val gdpWeaningTo150: Double?
)

/** Una fecha o un número que no se puede leer invalida toda la respuesta; no se muestran datos a medias. */
fun WeightHistoryDto.toModel(): WeightHistory = WeightHistory(
    points = points.orEmpty().map {
        require(it.weightKg.isFinite() && it.weightKg > 0) { "Peso inválido" }
        WeightPoint(it.type, LocalDate.parse(it.date), it.weightKg, it.ageDays)
    },
    segments = segments.orEmpty().map {
        require(it.gainKg.isFinite() && it.days >= 0) { "Tramo inválido" }
        WeightSegment(it.fromType, LocalDate.parse(it.fromDate), it.toType, LocalDate.parse(it.toDate),
            it.days, it.gainKg, it.gdpKgPerDay?.takeIf { gdp -> gdp.isFinite() })
    },
    gdpBirthToWeaning = summary?.gdpBirthToWeaning?.takeIf { it.isFinite() },
    gdpWeaningTo150 = summary?.gdpWeaningTo150?.takeIf { it.isFinite() }
)
