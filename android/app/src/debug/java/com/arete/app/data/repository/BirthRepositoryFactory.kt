package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage

// HU-26: la cuenta real guarda en la API; el modo demo (sin servidor) conserva el guardado simulado de HU-25.
object BirthRepositoryFactory {
    fun create(tokens: TokenStorage, remote: BirthRepository, simulated: BirthRepository): BirthRepository = object : BirthRepository {
        private suspend fun current() = if (tokens.getSession()?.isDemo == true) simulated else remote
        override suspend fun loadBirth(motherId: String) = current().loadBirth(motherId)
        override suspend fun save(context: com.arete.app.data.model.BirthContext, birthId: String,
                                  form: com.arete.app.data.model.BirthForm) =
            // Se guarda con la misma fuente que cargó la pantalla, aunque la sesión cambie en medio.
            (if (context.simulatedSave) simulated else remote).save(context, birthId, form)
    }
}
