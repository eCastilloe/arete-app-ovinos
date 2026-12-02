package com.arete.app.data.model

import java.time.LocalDate

/** HU-51 · Indicadores productivos de un rancho en un periodo (API de HU-50). */
data class IndicatorValue(val value: Double?, val text: String, val numerator: Double, val denominator: Int) {
    /** Sin denominador no hay valor: la API responde "Sin datos" y nunca divide entre cero. */
    val hasData get() = value != null
}

data class Indicators(
    val ranchId: String,
    val from: LocalDate,
    val to: LocalDate,
    val pregnancy: IndicatorValue,
    val calving: IndicatorValue,
    val prolificacy: IndicatorValue,
    val mortality: IndicatorValue,
    val weaningWeight: IndicatorValue
) {
    /** CA-10.4: la mortalidad se resalta cuando supera el umbral de RF-10. */
    val mortalityAlert get() = mortality.value?.let { it > MORTALITY_ALERT_PERCENT } ?: false
}

/** RF-10: mortalidad nacimiento–destete por encima de 3 % se marca como alerta. */
const val MORTALITY_ALERT_PERCENT = 3.0
