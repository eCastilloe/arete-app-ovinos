package com.arete.app.data.model

import java.time.LocalDate

/** HU-38: método de concepción del empadre (MN/IA/TE, igual que la API de HU-37). */
enum class BreedingMethod(val code: String, val label: String) {
    NATURAL("MN", "Monta natural"),
    INSEMINATION("IA", "Inseminación"),
    EMBRYO("TE", "Transferencia de embrión")
}

enum class BreedingField { FEMALES, SIRE, START, END }

/** Diagnóstico de preñez que se envía a PATCH /empadres/{id}/diagnostico. */
enum class Diagnosis(val code: String) { PREGNANT("gestante"), EMPTY("vacia") }

const val MAX_BREEDING_FEMALES = 200
const val MAX_EXTERNAL_SIRE = 80

data class BreedingForm(
    val selected: Set<String> = emptySet(),
    val method: BreedingMethod = BreedingMethod.NATURAL,
    val sireId: String? = null,
    val externalSire: String = "",
    val startDate: String = "",
    val endDate: String = ""
)

/** Empadre tal como lo devuelve la API (EventoSalida); las fechas ya vienen en ISO. */
data class BreedingEvent(
    val id: String, val femaleId: String, val folio: String, val method: String,
    val startDate: LocalDate, val endDate: LocalDate?, val status: String, val result: String,
    val windowStart: LocalDate, val windowEnd: LocalDate
)

/** Hembras que pueden empadrarse: activas, del rancho y no crías (la API rechaza lo demás). */
fun eligibleFemales(records: List<AnimalRecord>): List<AnimalRecord> = records.filter {
    it.form.sex == AnimalSex.FEMALE && it.form.category in setOf(AnimalCategory.EWE, AnimalCategory.REPLACEMENT) &&
        it.situation == AnimalSituation.ACTIVE && !it.isDeleted && !it.isExternal
}.sortedBy { it.form.folio }

/** Sementales del rancho: machos activos de categoría semental. */
fun eligibleSires(records: List<AnimalRecord>): List<AnimalRecord> = records.filter {
    it.form.sex == AnimalSex.MALE && it.form.category == AnimalCategory.STUD &&
        it.situation == AnimalSituation.ACTIVE && !it.isDeleted && !it.isExternal
}.sortedBy { it.form.folio }

/** Las mismas reglas que EmpadreCrear en la API, para no enviar algo que se rechazará. */
fun validateBreeding(form: BreedingForm, sires: List<AnimalRecord>, today: LocalDate): Map<BreedingField, String> {
    val errors = mutableMapOf<BreedingField, String>()
    when {
        form.selected.isEmpty() -> errors[BreedingField.FEMALES] = "Elige al menos una hembra."
        form.selected.size > MAX_BREEDING_FEMALES -> errors[BreedingField.FEMALES] = "Máximo $MAX_BREEDING_FEMALES hembras por empadre."
    }
    val external = form.externalSire.trim()
    when {
        form.sireId != null && external.isNotEmpty() ->
            errors[BreedingField.SIRE] = "Elige un semental del rancho o escribe uno externo, no ambos."
        form.sireId != null && sires.none { it.id == form.sireId } ->
            errors[BreedingField.SIRE] = "El semental debe ser un macho del rancho."
        external.length > MAX_EXTERNAL_SIRE ->
            errors[BreedingField.SIRE] = "El semental externo admite máximo $MAX_EXTERNAL_SIRE caracteres."
    }
    val start = parseBirthDate(form.startDate)
    when {
        start == null -> errors[BreedingField.START] = "Escribe la fecha como dd/mm/aaaa."
        start.isAfter(today) -> errors[BreedingField.START] = "La fecha no puede estar en el futuro."
    }
    if (form.endDate.isNotBlank()) {
        val end = parseBirthDate(form.endDate)
        when {
            form.method != BreedingMethod.NATURAL -> errors[BreedingField.END] = "El rango de fechas solo aplica a monta natural."
            end == null -> errors[BreedingField.END] = "Escribe la fecha como dd/mm/aaaa."
            end.isAfter(today) -> errors[BreedingField.END] = "La fecha no puede estar en el futuro."
            start != null && end.isBefore(start) -> errors[BreedingField.END] = "El fin del empadre no puede ser anterior al inicio."
        }
    }
    return errors
}

/** "Parto probable: 12/05/2027 al 20/05/2027" (o una sola fecha si la ventana es de un día). */
fun probableBirthText(event: BreedingEvent): String =
    if (event.windowStart == event.windowEnd) "Parto probable: ${event.windowStart.format(BirthDateFormat)}"
    else "Parto probable: ${event.windowStart.format(BirthDateFormat)} al ${event.windowEnd.format(BirthDateFormat)}"
