package com.arete.app.ui.navigation

object AppRoutes {
    const val LOGIN = "login"
    const val TEAM = "team"
    const val HOME = "home"
    const val INVENTORY = "inventory"
    const val SABANA = "sabana"
    // Empadre y diagnóstico de preñez (HU-38).
    const val BREEDING = "empadre"
    const val DIAGNOSIS = "diagnostico-prenez"
    // HU-51: tablero de indicadores del rancho activo.
    const val INDICATORS = "indicators"
    // Ficha del animal (HU-20). La usan el inventario y "Leer arete" (HU-53).
    const val ARG_ANIMAL_ID = "animalId"
    const val ANIMAL_DETAIL = "animal/{$ARG_ANIMAL_ID}"
    const val GENEALOGY = "animal/{$ARG_ANIMAL_ID}/familia"
    fun genealogy(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/familia"
    const val ANIMAL_DISCHARGE = "animal/{$ARG_ANIMAL_ID}/baja"
    fun animalDischarge(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/baja"

    // HU-34: pesaje desde la ficha.
    const val ANIMAL_WEANING = "animal/{$ARG_ANIMAL_ID}/destete"
    fun animalWeaning(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/destete"
    const val ANIMAL_WEIGHING = "animal/{$ARG_ANIMAL_ID}/pesaje"
    fun animalWeighing(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/pesaje"
    // Asistente de parto (HU-25): parte de la ficha de la madre.
    const val BIRTH_WIZARD = "animal/{$ARG_ANIMAL_ID}/parto"
    fun birthWizard(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}/parto"

    // Detalle de parto bloqueado (HU-27).
    const val ARG_BIRTH_ID = "birthId"
    const val BIRTH_DETAIL = "parto/{$ARG_BIRTH_ID}"
    fun birthDetail(birthId: String): String = "parto/${android.net.Uri.encode(birthId)}"

    const val ANIMAL_EDITOR = "animal-editor?animalId={animalId}"
    fun animalEditor(animalId: String = ""): String = "animal-editor?animalId=${android.net.Uri.encode(animalId)}"

    fun animalDetail(animalId: String): String = "animal/${android.net.Uri.encode(animalId)}"
}
