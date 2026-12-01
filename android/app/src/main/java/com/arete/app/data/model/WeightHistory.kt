package com.arete.app.data.model

import java.time.LocalDate

/** HU-36: historial de pesos de un animal y su ganancia diaria (GDP), calculada por la API. */
data class WeightPoint(val type: String, val date: LocalDate, val weightKg: Double, val ageDays: Int?)

/** GDP entre dos pesos consecutivos. Sin GDP cuando los dos pesos son del mismo día. */
data class WeightSegment(
    val fromType: String, val fromDate: LocalDate,
    val toType: String, val toDate: LocalDate,
    val days: Int, val gainKg: Double, val gdpKgPerDay: Double?
)

data class WeightHistory(
    val points: List<WeightPoint>,
    val segments: List<WeightSegment>,
    val gdpBirthToWeaning: Double?,
    val gdpWeaningTo150: Double?
)

fun weightTypeLabel(type: String): String = when (type) {
    "nacimiento" -> "Al nacer"
    "destete" -> "Destete"
    "d120" -> "120 días"
    "d150" -> "150 días"
    "evaluacion" -> "Evaluación"
    "control" -> "Control"
    else -> "Pesaje"
}
