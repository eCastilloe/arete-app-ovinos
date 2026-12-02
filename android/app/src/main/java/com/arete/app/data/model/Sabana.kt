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
data class SabanaDocument(val fileName: String, val bytes: ByteArray, val isDemo: Boolean = false) {
    /** La descarga y la entrega usan las mismas comprobaciones, antes de anunciar éxito. */
    fun validate() {
        require(bytes.size in 4..MAX_BYTES) { "El archivo está vacío o es demasiado grande." }
        require(bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) { "El archivo no tiene formato Excel." }
        require(isSafeFileName(fileName)) { "El nombre del archivo no es válido." }
    }

    companion object {
        const val MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val MAX_BYTES = 20_000_000
        fun isSafeFileName(name: String) = name.length <= 160 &&
            name.matches(Regex("[A-Za-z0-9_ .-]+\\.xlsx")) && !name.contains("..")
    }
}
data class SabanaReady(val context: SabanaContext, val document: SabanaDocument)
