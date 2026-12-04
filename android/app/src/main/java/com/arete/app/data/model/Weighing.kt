package com.arete.app.data.model

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** HU-34: tipos de pesaje que se capturan en la pantalla "Pesar" (el destete es HU-35). */
enum class WeighingType(val code: String, val label: String, val targetAgeDays: Int?) {
    D120("d120", "120 días", 120),
    D150("d150", "150 días", 150),
    EVALUATION("evaluacion", "Evaluación", null),
    CONTROL("control", "Control", null)
}

/** CA-08.2: la API acepta el pesaje, pero avisa si la edad se aleja más de esto del hito. */
const val AGE_TOLERANCE_DAYS = 10
const val AGE_WARNING = "Edad fuera de rango (±10 días)"

/** Días cumplidos a [on]; null sin fecha de nacimiento o si la fecha es anterior al nacimiento. */
fun ageInDays(birthDate: LocalDate?, on: LocalDate): Long? =
    birthDate?.takeUnless { it.isAfter(on) }?.let { ChronoUnit.DAYS.between(it, on) }

private val SUGGESTED_MILESTONES = listOf(WeighingType.D120, WeighingType.D150)

/**
 * Regla A (HU-34): se sugiere 120 o 150 días solo si la edad está a ±10 días del hito y el animal
 * todavía no lo tiene. Cualquier otro caso es Control; Evaluación no tiene edad y nunca se sugiere.
 */
fun suggestWeighingType(ageDays: Long?, registered: Set<WeighingType>): WeighingType {
    if (ageDays == null) return WeighingType.CONTROL
    return SUGGESTED_MILESTONES.firstOrNull { type ->
        type !in registered && kotlin.math.abs(ageDays - type.targetAgeDays!!) <= AGE_TOLERANCE_DAYS
    } ?: WeighingType.CONTROL
}

/** El aviso se da antes de enviar, porque la API guarda primero y advierte después. */
fun ageWarning(type: WeighingType, ageDays: Long?): String? {
    val target = type.targetAgeDays ?: return null
    if (ageDays == null) return null
    return if (kotlin.math.abs(ageDays - target) > AGE_TOLERANCE_DAYS) AGE_WARNING else null
}

/** Hitos únicos que el animal ya tiene en su historial (la API rechaza repetirlos). */
fun registeredMilestones(history: WeightHistory?): Set<WeighingType> {
    val codes = history?.points?.map { it.type }?.toSet() ?: return emptySet()
    return WeighingType.entries.filter { it != WeighingType.CONTROL && it.code in codes }.toSet()
}

/** Acepta "28,5" (teclado en español) igual que "28.5". */
fun parseDecimal(text: String): BigDecimal? = text.trim().replace(',', '.').toBigDecimalOrNull()

enum class WeighingField { WEIGHT, DATE, CIRCUMFERENCE }

data class WeighingForm(
    val type: WeighingType = WeighingType.CONTROL,
    val weightKg: String = "",
    val date: String = "",
    val circumferenceCm: String = ""
)

private val MAX_WEIGHT = BigDecimal(200)
private val MAX_CIRCUMFERENCE = BigDecimal(60)

/** Las mismas reglas que PesajeCrear en la API (CA-08.3), para no enviar algo que se rechazará. */
fun validateWeighing(form: WeighingForm, animal: AnimalRecord, today: LocalDate): Map<WeighingField, String> {
    val errors = mutableMapOf<WeighingField, String>()
    val weight = parseDecimal(form.weightKg)
    if (weight == null || weight.signum() <= 0 || weight > MAX_WEIGHT || weight.stripTrailingZeros().scale() > 2)
        errors[WeighingField.WEIGHT] = "Escribe un peso mayor a 0 y hasta 200 kg, con máximo 2 decimales."
    val date = parseBirthDate(form.date)
    val born = parseBirthDate(animal.form.birthDate)
    when {
        date == null -> errors[WeighingField.DATE] = "Escribe la fecha como dd/mm/aaaa."
        date.isAfter(today) -> errors[WeighingField.DATE] = "La fecha no puede estar en el futuro."
        born != null && date.isBefore(born) -> errors[WeighingField.DATE] = "La fecha es anterior al nacimiento del animal."
    }
    if (animal.form.sex == AnimalSex.MALE && form.circumferenceCm.isNotBlank()) {
        val cm = parseDecimal(form.circumferenceCm)
        if (cm == null || cm.signum() <= 0 || cm >= MAX_CIRCUMFERENCE || cm.stripTrailingZeros().scale() > 1)
            errors[WeighingField.CIRCUMFERENCE] = "Escribe una circunferencia mayor a 0 y menor a 60 cm, con máximo 1 decimal."
    }
    return errors
}
