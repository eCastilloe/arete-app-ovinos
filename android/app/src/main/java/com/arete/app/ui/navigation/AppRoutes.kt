package com.arete.app.ui.navigation

object AppRoutes {
    const val LOGIN = "login"
    const val HOME = "home"
    const val INVENTORY = "inventory"
    // Provisional (HU-53). HU-19 conserva esta ruta para la ficha real.
    const val ARG_ANIMAL_ID = "animalId"
    const val ANIMAL_DETAIL = "animal/{$ARG_ANIMAL_ID}"
    const val ANIMAL_DISCHARGE = "animal/{$ARG_ANIMAL_ID}/baja"
    fun animalDischarge(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/baja"

    const val ANIMAL_EDITOR = "animal-editor?animalId={animalId}"
    fun animalEditor(animalId: String = ""): String = "animal-editor?animalId=${android.net.Uri.encode(animalId)}"

    fun animalDetail(animalId: String): String = "animal/$animalId"
}
