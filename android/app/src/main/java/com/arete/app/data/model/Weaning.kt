package com.arete.app.data.model

import java.math.BigDecimal
import java.time.LocalDate

/** HU-35: a dónde va la cría al destetarse. La recría solo aplica a hembras (la API lo rechaza en machos). */
enum class WeaningDestination(val code: String, val label: String, val femaleOnly: Boolean = false) {
    FATTENING("engorda", "Engorda"),
    SALE("venta", "Venta"),
    REPLACEMENT("recria_reemplazo", "Recría (reemplazo)", femaleOnly = true)
}

enum class WeaningField { WEIGHT, DATE, DESTINATION }

data class WeaningForm(
    val destination: WeaningDestination? = null,
    val weightKg: String = "",
    val date: String = ""
)

private val MAX_WEIGHT = BigDecimal(200)

/** Solo se desteta una cría lactante, activa y del rancho (la API responde 409 si no). */
fun canWean(animal: AnimalRecord): Boolean =
    animal.form.category == AnimalCategory.SUCKLING && animal.situation == AnimalSituation.ACTIVE &&
        !animal.isDeleted && !animal.isExternal

fun destinationsFor(sex: AnimalSex): List<WeaningDestination> =
    WeaningDestination.entries.filter { !it.femaleOnly || sex == AnimalSex.FEMALE }

/** Las mismas reglas que DesteteCrear en la API, para no enviar algo que se rechazará. */
fun validateWeaning(form: WeaningForm, animal: AnimalRecord, today: LocalDate): Map<WeaningField, String> {
    val errors = mutableMapOf<WeaningField, String>()
    val weight = parseDecimal(form.weightKg)
    if (weight == null || weight.signum() <= 0 || weight > MAX_WEIGHT || weight.stripTrailingZeros().scale() > 2)
        errors[WeaningField.WEIGHT] = "Escribe un peso mayor a 0 y hasta 200 kg, con máximo 2 decimales."
    val date = parseBirthDate(form.date)
    val born = parseBirthDate(animal.form.birthDate)
    when {
        date == null -> errors[WeaningField.DATE] = "Escribe la fecha como dd/mm/aaaa."
        date.isAfter(today) -> errors[WeaningField.DATE] = "La fecha no puede estar en el futuro."
        born != null && date.isBefore(born) -> errors[WeaningField.DATE] = "La fecha es anterior al nacimiento de la cría."
    }
    val destination = form.destination
    when {
        destination == null -> errors[WeaningField.DESTINATION] = "Elige a dónde va la cría."
        destination.femaleOnly && animal.form.sex != AnimalSex.FEMALE ->
            errors[WeaningField.DESTINATION] = "La recría solo aplica a hembras; elige engorda o venta."
    }
    return errors
}
