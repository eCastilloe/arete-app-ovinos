package com.arete.app.alerts

import com.arete.app.data.local.TokenStorage

object AlertDataSourceFactory {
    // Release no tiene modo demo: siempre la fuente real del rancho activo (HU-39 parte 2).
    @Suppress("UNUSED_PARAMETER")
    fun create(tokenStorage: TokenStorage, remote: AlertDataSource): AlertDataSource = remote
}
