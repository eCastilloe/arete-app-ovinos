package com.arete.app.data.repository

import com.arete.app.data.model.WeightHistory
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.dto.toModel

/**
 * HU-36: historial de pesos y GDP de la ficha. Se carga aparte de la ficha para que una falla
 * de esta consulta no impida ver el resto de los datos del animal.
 * Regresa null cuando la sesión no tiene historial real (modo demo).
 */
fun interface AnimalWeightsRepository {
    suspend fun loadWeights(animalId: String): WeightHistory?
}

class RemoteAnimalWeightsRepository(private val api: AnimalApiService) : AnimalWeightsRepository {
    override suspend fun loadWeights(animalId: String): WeightHistory {
        val dto = api.weights(animalId)
        // La API valida el rancho; aquí solo se descarta una respuesta de otro animal.
        check(dto.animalId == animalId) { "Historial de otro animal" }
        return dto.toModel()
    }
}

/** Igual que la ficha: si cambió el rancho activo durante la consulta, la respuesta se descarta. */
fun scopedWeights(scope: RanchScope, isDemo: suspend () -> Boolean, remote: AnimalWeightsRepository) =
    AnimalWeightsRepository { animalId ->
        scope.check()
        if (isDemo()) null else remote.loadWeights(animalId).also { scope.check() }
    }
