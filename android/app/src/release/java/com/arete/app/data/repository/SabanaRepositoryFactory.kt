package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage

object SabanaRepositoryFactory {
    // Release no tiene modo demo: siempre el endpoint real de HU-48.
    @Suppress("UNUSED_PARAMETER")
    fun create(tokens: TokenStorage, remote: SabanaRepository): SabanaRepository = remote
}
