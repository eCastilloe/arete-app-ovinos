package com.arete.app.data.repository

import com.arete.app.data.model.GenealogySnapshot

interface GenealogyRepository {
    suspend fun load(animalId: String): GenealogySnapshot
}

class GenealogyAccessException : Exception()
class GenealogyIncompleteException(cause: Throwable? = null) : Exception(cause)
