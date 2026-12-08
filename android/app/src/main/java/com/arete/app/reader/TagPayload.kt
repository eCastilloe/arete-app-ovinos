package com.arete.app.reader

import java.nio.charset.Charset

/**
 * HU-54: qué lleva grabado un arete y cómo se obtiene el id del animal.
 *
 * El sticker NFC y el QR impreso llevan lo mismo: `arete://animal/<uuid>`, o solo el UUID.
 * Así cualquier app para grabar NFC o generar QR sirve, y el resultado es igual con los dos.
 * Esta parte no usa clases de Android para poder probarla sin dispositivo.
 */
object TagPayload {
    const val SCHEME_PREFIX = "arete://animal/"
    const val NOT_ARETE_MESSAGE = "Este arete no tiene un código de Arete. Revisa que sea del rancho."

    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** Lo que se graba en un arete nuevo. */
    fun encode(animalId: String): String = SCHEME_PREFIX + animalId.lowercase()

    /** Id del animal (UUID en minúsculas) o null si el contenido no es de Arete. */
    fun animalId(content: String): String? {
        val text = content.trim()
        val candidate = if (text.startsWith(SCHEME_PREFIX, ignoreCase = true)) {
            text.substring(SCHEME_PREFIX.length).trimEnd('/')
        } else text
        return candidate.takeIf { uuid.matches(it) }?.lowercase()
    }

    /** Resultado de leer un arete: el animal o un mensaje claro para el productor. */
    fun result(content: String?): ReadResult =
        content?.let(::animalId)?.let { ReadResult.Success(it) } ?: ReadResult.Failure(NOT_ARETE_MESSAGE)

    // ---- Registros NDEF (NFC Forum): solo los dos que graban las apps comunes ----

    const val TNF_WELL_KNOWN: Short = 0x01
    const val TNF_ABSOLUTE_URI: Short = 0x03
    private val RTD_TEXT = byteArrayOf('T'.code.toByte())
    private val RTD_URI = byteArrayOf('U'.code.toByte())

    /** Abreviaturas del registro URI (NFC Forum URI RTD, tabla 3). */
    private val URI_PREFIXES = listOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
        "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://",
        "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:", "sip:",
        "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://", "tcpobex://", "irdaobex://",
        "file://", "urn:epc:id:", "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:"
    )

    /** Texto de un registro NDEF de texto o URI; null si es de otro tipo o viene dañado. */
    fun recordText(tnf: Short, type: ByteArray, payload: ByteArray): String? = when {
        tnf == TNF_ABSOLUTE_URI -> String(type, Charsets.UTF_8)
        tnf != TNF_WELL_KNOWN || payload.isEmpty() -> null
        type.contentEquals(RTD_TEXT) -> {
            val status = payload[0].toInt()
            val languageLength = status and 0x3F
            val charset = if (status and 0x80 != 0) Charset.forName("UTF-16") else Charsets.UTF_8
            if (1 + languageLength > payload.size) null
            else String(payload, 1 + languageLength, payload.size - 1 - languageLength, charset)
        }
        type.contentEquals(RTD_URI) ->
            URI_PREFIXES.getOrNull(payload[0].toInt() and 0xFF)?.let { it + String(payload, 1, payload.size - 1, Charsets.UTF_8) }
        else -> null
    }

    /** Primer registro con un id de Arete; si ninguno lo tiene, el mensaje para el productor. */
    fun fromRecords(records: List<Triple<Short, ByteArray, ByteArray>>): ReadResult =
        records.firstNotNullOfOrNull { (tnf, type, payload) -> recordText(tnf, type, payload)?.let(::animalId) }
            ?.let { ReadResult.Success(it) } ?: ReadResult.Failure(NOT_ARETE_MESSAGE)
}
