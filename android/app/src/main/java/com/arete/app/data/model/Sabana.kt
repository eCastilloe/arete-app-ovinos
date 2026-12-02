package com.arete.app.data.model

import java.time.LocalDate

data class SabanaRequest(val from: LocalDate? = null, val to: LocalDate? = null, val includeInactive: Boolean = false) {
    fun validate(): String? = when {
        listOfNotNull(from, to).any { it.year !in 1..9999 } -> "Escribe fechas válidas con formato AAAA-MM-DD."
        (from == null) != (to == null) -> "Completa ambas fechas o deja ambas vacías."
        from != null && to != null && from > to -> "La fecha inicial no puede ser posterior a la final."
        else -> null
    }
}
data class SabanaContext(val ranchId: String, val ranchName: String, val sessionKey: String,
    val canExport: Boolean, val isDemo: Boolean = false)
data class SabanaDocument(val fileName: String, val bytes: ByteArray, val isDemo: Boolean = false)
data class SabanaReady(val context: SabanaContext, val document: SabanaDocument)
