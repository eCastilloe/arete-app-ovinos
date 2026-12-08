package com.arete.app.reader

import org.junit.Assert.*
import org.junit.Test

/** HU-54: el sticker NFC y el QR impreso llevan lo mismo y dan el mismo animal. */
class TagPayloadTest {
    private val id = "3f2b8c1e-9d4a-4e6b-8f00-1a2b3c4d5e6f"

    @Test fun acceptsTheAreteLinkAndTheBareId() {
        assertEquals(id, TagPayload.animalId("arete://animal/$id"))
        assertEquals(id, TagPayload.animalId("  ARETE://animal/${id.uppercase()}/ \n"))
        assertEquals(id, TagPayload.animalId(id.uppercase()))
        assertEquals("arete://animal/$id", TagPayload.encode(id.uppercase()))
        assertEquals(id, TagPayload.animalId(TagPayload.encode(id)))
    }

    @Test fun rejectsContentThatIsNotArete() {
        listOf("", "folio 312", "https://ejemplo.mx/animal/$id", "arete://parto/$id", "arete://animal/$id-extra", "$id;DROP")
            .forEach { assertNull(it, TagPayload.animalId(it)) }
        assertEquals(ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE), TagPayload.result("SINIIGA 12345"))
        assertEquals(ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE), TagPayload.result(null))
        assertEquals(ReadResult.Success(id), TagPayload.result("arete://animal/$id"))
    }

    private fun textRecord(text: String, language: String = "es", utf16: Boolean = false): Triple<Short, ByteArray, ByteArray> {
        val body = text.toByteArray(if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
        val status = (if (utf16) 0x80 else 0) or language.length
        return Triple(TagPayload.TNF_WELL_KNOWN, byteArrayOf('T'.code.toByte()),
            byteArrayOf(status.toByte()) + language.toByteArray(Charsets.US_ASCII) + body)
    }

    private fun uriRecord(prefix: Int, rest: String) = Triple(TagPayload.TNF_WELL_KNOWN, byteArrayOf('U'.code.toByte()),
        byteArrayOf(prefix.toByte()) + rest.toByteArray(Charsets.UTF_8))

    @Test fun readsTextAndUriRecordsWrittenByCommonApps() {
        assertEquals(ReadResult.Success(id), TagPayload.fromRecords(listOf(textRecord(id))))
        assertEquals(ReadResult.Success(id), TagPayload.fromRecords(listOf(textRecord("arete://animal/$id", utf16 = true))))
        assertEquals(ReadResult.Success(id), TagPayload.fromRecords(listOf(uriRecord(0x00, "arete://animal/$id"))))
        val absolute = Triple(TagPayload.TNF_ABSOLUTE_URI, "arete://animal/$id".toByteArray(), ByteArray(0))
        assertEquals(ReadResult.Success(id), TagPayload.fromRecords(listOf(absolute)))
        // Abreviatura "https://" (0x04): se reconstruye, pero no es de Arete.
        assertEquals("https://ejemplo.mx", TagPayload.recordText(TagPayload.TNF_WELL_KNOWN, byteArrayOf('U'.code.toByte()),
            byteArrayOf(0x04) + "ejemplo.mx".toByteArray()))
    }

    @Test fun usesTheFirstAreteRecordAndExplainsWhenThereIsNone() {
        val records = listOf(uriRecord(0x04, "ejemplo.mx"), textRecord("hola"), textRecord(id))
        assertEquals(ReadResult.Success(id), TagPayload.fromRecords(records))
        assertEquals(ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE), TagPayload.fromRecords(records.dropLast(1)))
        assertEquals(ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE), TagPayload.fromRecords(emptyList()))
    }

    @Test fun damagedRecordsDoNotCrash() {
        // Longitud de idioma mayor que el registro, prefijo URI fuera de la tabla y registro vacío.
        assertNull(TagPayload.recordText(TagPayload.TNF_WELL_KNOWN, byteArrayOf('T'.code.toByte()), byteArrayOf(0x3F, 0x65)))
        assertNull(TagPayload.recordText(TagPayload.TNF_WELL_KNOWN, byteArrayOf('U'.code.toByte()), byteArrayOf(0x7F) + id.toByteArray()))
        assertNull(TagPayload.recordText(TagPayload.TNF_WELL_KNOWN, byteArrayOf('T'.code.toByte()), ByteArray(0)))
        assertNull(TagPayload.recordText(0x02, "text/plain".toByteArray(), id.toByteArray()))
    }
}
