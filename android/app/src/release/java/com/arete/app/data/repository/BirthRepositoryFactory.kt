package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage

// HU-26: release no tiene modo demo; el parto siempre se guarda en la API.
object BirthRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(tokens: TokenStorage, remote: BirthRepository, simulated: BirthRepository): BirthRepository = remote
}
