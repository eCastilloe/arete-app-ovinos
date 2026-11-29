package com.arete.app.data.model

import java.time.LocalDate

enum class DischargeType(val label: String, val code: String, val situation: AnimalSituation) {
    DEATH("Muerte", "muerte", AnimalSituation.DEAD),
    SALE("Venta", "venta", AnimalSituation.SOLD),
    CULL("Desecho", "desecho", AnimalSituation.CULLED)
}

data class DischargeForm(val type: DischargeType? = null, val date: String = "", val cause: String = "", val notes: String = "")
data class AnimalDischarge(val id: String, val form: DischargeForm)
data class DischargeContext(val animal: AnimalRecord, val ranchName: String, val canEdit: Boolean,
    val sessionId: String, val isDemo: Boolean = false) {
    val canDischarge get() = canEdit && animal.situation == AnimalSituation.ACTIVE && !animal.isDeleted && !animal.isExternal
}

fun validateDischarge(form: DischargeForm, animal: AnimalRecord, today: LocalDate): Map<String, String> = buildMap {
    if (form.type == null) put("type", "Elige el motivo de la baja.")
    val date = parseBirthDate(form.date)
    val birth = parseBirthDate(animal.form.birthDate)
    if (date == null || date > today) put("date", "Escribe una fecha válida (dd/mm/aaaa), que no sea futura.")
    else if (birth != null && date < birth) put("date", "La baja no puede ser anterior al nacimiento.")
    if (form.type == DischargeType.DEATH && form.cause.isBlank() && form.notes.isBlank())
        put("cause", "Indica la causa de la muerte o escribe una observación.")
    if (form.cause.trim().length > 250) put("cause", "La causa admite hasta 250 caracteres.")
    if (form.notes.trim().length > 500) put("notes", "Las observaciones admiten hasta 500 caracteres.")
}
