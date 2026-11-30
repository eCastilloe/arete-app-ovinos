package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage

object SabanaRepositoryFactory {
    fun create(tokens: TokenStorage, pending: SabanaRepository): SabanaRepository = pending
}
