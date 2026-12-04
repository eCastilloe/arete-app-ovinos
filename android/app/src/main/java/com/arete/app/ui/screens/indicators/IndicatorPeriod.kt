package com.arete.app.ui.screens.indicators

import java.time.LocalDate

/** Periodos del selector (HU-51). La API recibe `desde` y `hasta` inclusive. */
enum class IndicatorPeriod(val label: String) {
    THIS_YEAR("Este año"),
    LAST_12_MONTHS("Últimos 12 meses"),
    LAST_6_MONTHS("Últimos 6 meses"),
    LAST_3_MONTHS("Últimos 3 meses");

    fun range(today: LocalDate): Pair<LocalDate, LocalDate> = when (this) {
        THIS_YEAR -> LocalDate.of(today.year, 1, 1) to today
        LAST_12_MONTHS -> today.minusMonths(12).plusDays(1) to today
        LAST_6_MONTHS -> today.minusMonths(6).plusDays(1) to today
        LAST_3_MONTHS -> today.minusMonths(3).plusDays(1) to today
    }
}
