package com.arete.app.data.model

import java.time.LocalDate
import java.time.Period

/** Calendar months, not an approximation of 30 days per month. */
data class AnimalAge(val months: Long, val days: Int) {
    val label: String get() = "$months ${if (months == 1L) "mes" else "meses"} $days ${if (days == 1) "día" else "días"}"
}

fun animalAge(birthDate: LocalDate?, onDate: LocalDate): AnimalAge? {
    if (birthDate == null || birthDate.isAfter(onDate)) return null
    val period = Period.between(birthDate, onDate)
    return AnimalAge(period.toTotalMonths(), period.days)
}

data class AnimalDetail(
    val animal: AnimalRecord,
    val ranchName: String,
    val motherLabel: String,
    val fatherLabel: String,
    val canEdit: Boolean,
    val isDemo: Boolean,
    val birthWeightKg: Double? = null,
    val circumferenceDate: String? = null,
    val entryReasonLabel: String = animal.form.reason?.label.orEmpty(),
    /** HU-42: sin señal, la ficha sale de la copia guardada en este momento. */
    val savedOfflineAt: java.time.Instant? = null,
    /** HU-43: estado de sincronización de lo capturado en este celular para este animal. */
    val syncBadge: SyncBadge? = null,
    /** HU-25 y HU-34: puede registrar partos y pesajes (puede_capturar), que es distinto de editar la ficha (HU-12). */
    val canCapture: Boolean = false
) {
    /** Tiene un alta o edición que todavía no llega al servidor. */
    val pendingSync: Boolean get() = syncBadge?.state == SyncState.PENDING
}

/** Prefer a measured weight; birth weight is only a fallback. */
val AnimalDetail.displayWeightKg: Double? get() = animal.lastWeightKg?.takeIf { it.isFinite() && it > 0 }
    ?: birthWeightKg?.takeIf { it.isFinite() && it > 0 }
val AnimalDetail.usesBirthWeight: Boolean get() = animal.lastWeightKg?.takeIf { it.isFinite() && it > 0 } == null && displayWeightKg != null
