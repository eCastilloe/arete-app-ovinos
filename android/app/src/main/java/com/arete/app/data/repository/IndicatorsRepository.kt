package com.arete.app.data.repository

import com.arete.app.data.model.Indicators
import java.time.LocalDate

fun interface IndicatorsRepository {
    suspend fun load(from: LocalDate, to: LocalDate): Indicators
}

class IndicatorsUnavailableException : Exception()
