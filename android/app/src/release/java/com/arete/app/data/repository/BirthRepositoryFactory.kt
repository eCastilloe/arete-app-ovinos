package com.arete.app.data.repository

import com.arete.app.data.model.AnimalEditorContext

// HU-25: el guardado del parto todavía es simulado; release no ofrece el asistente hasta HU-26.
object BirthRepositoryFactory {
    const val AVAILABLE = false
    @Suppress("UNUSED_PARAMETER")
    fun create(readRanch: suspend (String) -> AnimalEditorContext): BirthRepository? = null
}
