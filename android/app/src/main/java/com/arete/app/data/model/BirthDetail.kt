package com.arete.app.data.model

import java.time.LocalDate

/** HU-27 · Detalle de un parto guardado. Es de solo lectura: un parto bloqueado no se edita (CA-06.4). */
data class BirthDetail(
    val id: String,
    val ranchId: String,
    val motherId: String,
    val motherFolio: String,
    val date: LocalDate,
    val bornCount: Int,
    val liveCount: Int,
    val status: BirthStatus,
    /** Registrado por la Asociación después de cerrar el mes (HU-29). */
    val lateRegistration: Boolean,
    val lambs: List<BirthDetailLamb>,
    val photoIds: List<String>
)

data class BirthDetailLamb(val order: Int, val sex: AnimalSex, val alive: Boolean, val weightKg: Double?,
                           val lambId: String?, val folio: String?)

enum class BirthStatus(val label: String?) {
    REGISTERED(null), CORRECTED("Corregido"), VOIDED("Anulado");

    companion object {
        fun from(code: String?): BirthStatus = when (code) {
            "corregido" -> CORRECTED
            "anulado" -> VOIDED
            else -> REGISTERED
        }
    }
}

/** Marcas que se muestran junto al candado: "Alta extemporánea", "Corregido" o "Anulado". */
fun BirthDetail.marks(): List<String> = listOfNotNull("Alta extemporánea".takeIf { lateRegistration }, status.label)

/** La foto de evidencia: descargada con URL firmada, la copia del celular mientras se sube, o ninguna. */
sealed interface BirthDetailPhoto {
    data class Remote(val bytes: ByteArray) : BirthDetailPhoto
    /** Todavía no se sube al servidor; [localPath] es la copia guardada en este celular, si existe. */
    data class Pending(val localPath: String?) : BirthDetailPhoto
    data object None : BirthDetailPhoto
}
