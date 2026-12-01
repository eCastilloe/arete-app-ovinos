package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage
import com.arete.app.data.model.*
import com.arete.app.reader.SimulatedLectorArete
import java.time.LocalDate

/** Debug-only, explicit demo session. No network writes or seed records in a real ranch. */
object GenealogyRepositoryFactory {
    fun create(tokens: TokenStorage, remote: GenealogyRepository): GenealogyRepository =
        object : GenealogyRepository {
            override suspend fun load(animalId: String): GenealogySnapshot =
                if (tokens.getSession()?.isDemo == true) DemoGenealogyData.snapshot(animalId)
                else SessionGenealogyRepository(remote, tokens::getSession).load(animalId)
        }
}

object DemoGenealogyData {
    // Mismos animales que el inventario demo (DemoInventoryData) para que cada familiar abra su ficha HU-20.
    // La madre es H-4, el id que abre el lector simulado (HU-53).
    const val MOTHER_ID = SimulatedLectorArete.TEST_ANIMAL_ID
    const val FATHER_ID = "animal-10000"
    const val CHILD_ID = "animal-20000"
    private val mother = GenealogyAnimal(MOTHER_ID, "H-4", AnimalSex.FEMALE, AnimalSituation.ACTIVE)
    private val father = GenealogyAnimal(FATHER_ID, "312", AnimalSex.MALE, AnimalSituation.ACTIVE)
    private val animals = listOf(mother, father,
        GenealogyAnimal(CHILD_ID, "C-1", AnimalSex.FEMALE, AnimalSituation.ACTIVE),
        GenealogyAnimal("animal-30001", "BAJA-02", AnimalSex.MALE, AnimalSituation.DEAD),
        GenealogyAnimal("animal-30000", "BAJA-01", AnimalSex.FEMALE, AnimalSituation.SOLD),
        GenealogyAnimal("animal-20001", "C-2", AnimalSex.MALE, AnimalSituation.ACTIVE))
    private val births = listOf(
        GenealogyBirth("parto-ejemplo-3", LocalDate.of(2026, 11, 15), listOf(
            GenealogyChild("3-1", animals[2], AnimalSex.FEMALE, true, 1),
            GenealogyChild("3-2", animals[3], AnimalSex.MALE, true, 2))),
        GenealogyBirth("parto-ejemplo-2", LocalDate.of(2026, 3, 10), listOf(
            GenealogyChild("2-1", animals[4], AnimalSex.FEMALE, true, 1))),
        GenealogyBirth("parto-ejemplo-1", LocalDate.of(2025, 7, 5), listOf(
            GenealogyChild("1-1", animals[5], AnimalSex.MALE, true, 1),
            GenealogyChild("1-2", null, AnimalSex.FEMALE, false, 2))))

    fun snapshot(animalId: String): GenealogySnapshot {
        val animal = animals.find { it.id == animalId } ?: throw GenealogyAccessException()
        val isParent = animal.id in listOf(MOTHER_ID, FATHER_ID)
        return GenealogySnapshot("familia-ejemplo", "Rancho de ejemplo", animal,
            if (isParent) GenealogyParent("Desconocida") else GenealogyParent(mother.folio, mother),
            if (isParent) GenealogyParent("Externo · EXT-01") else GenealogyParent(father.folio, father),
            when (animal.id) {
                MOTHER_ID -> births
                FATHER_ID -> births.map { birth -> birth.copy(children = birth.children.filter { it.animal != null }) }
                else -> emptyList()
            }, isDemo = true)
    }
}
