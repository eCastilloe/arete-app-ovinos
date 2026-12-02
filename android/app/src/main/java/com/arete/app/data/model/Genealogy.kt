package com.arete.app.data.model

import java.time.LocalDate

data class GenealogyAnimal(val id: String, val folio: String, val sex: AnimalSex, val situation: AnimalSituation)
data class GenealogyParent(val label: String, val animal: GenealogyAnimal? = null)
data class GenealogyChild(val key: String, val animal: GenealogyAnimal?, val sex: AnimalSex, val bornAlive: Boolean, val order: Int)
data class GenealogyBirth(val id: String, val date: LocalDate, val children: List<GenealogyChild>)
data class GenealogySnapshot(
    val ranchId: String,
    val ranchName: String,
    val animal: GenealogyAnimal,
    val mother: GenealogyParent,
    val father: GenealogyParent,
    val births: List<GenealogyBirth>,
    val ungroupedChildren: List<GenealogyAnimal> = emptyList(),
    val isDemo: Boolean = false
)
