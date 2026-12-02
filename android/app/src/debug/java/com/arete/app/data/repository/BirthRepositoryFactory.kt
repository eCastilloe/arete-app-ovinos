package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage
import com.arete.app.data.model.BirthContext

// HU-25: en debug el asistente de parto funciona con el guardado simulado (sin servidor). La cuenta
// real lee su rancho con permiso de lectura; el modo demo usa los animales de ejemplo.
object BirthRepositoryFactory {
    const val AVAILABLE = true
    fun create(tokens: TokenStorage, remote: suspend (String) -> BirthContext,
               demo: suspend (String) -> BirthContext): BirthRepository? =
        SimulatedBirthRepository({ id -> if (tokens.getSession()?.isDemo == true) demo(id) else remote(id) })
}
