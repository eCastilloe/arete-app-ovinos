package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage

object GenealogyRepositoryFactory {
    fun create(tokens: TokenStorage, remote: GenealogyRepository): GenealogyRepository =
        SessionGenealogyRepository(remote, tokens::getSession)
}
