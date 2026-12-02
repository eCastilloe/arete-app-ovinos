package com.arete.app.data.repository

import com.arete.app.data.model.AnimalEditorContext

// HU-25: en debug el asistente de parto funciona con el guardado simulado (sin servidor).
object BirthRepositoryFactory {
    const val AVAILABLE = true
    fun create(readRanch: suspend (String) -> AnimalEditorContext): BirthRepository? = SimulatedBirthRepository(readRanch)
}
