package com.arete.app.birth

import com.arete.app.data.local.PhotoCompression
import com.arete.app.data.model.MAX_BIRTH_PHOTO_BYTES
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** CA-N01.3: la foto del parto queda en 500 KB o menos antes de guardarse. */
class PhotoCompressionTest {
    // Simula un JPEG: el tamaño crece con el área y con la calidad.
    private fun fakeJpeg(bytesAtFullSize: Int) = { side: Int, quality: Int ->
        ByteArray((bytesAtFullSize.toLong() * side * side / (1600L * 1600L) * quality / 85).toInt())
    }

    @Test fun smallPhotoKeepsTheBestQuality() {
        val tried = mutableListOf<Pair<Int, Int>>()
        val bytes = PhotoCompression.compressToLimit(MAX_BIRTH_PHOTO_BYTES) { side, q -> tried += side to q; ByteArray(200_000) }
        assertEquals(200_000, bytes.size)
        assertEquals(listOf(1600 to 85), tried)
    }

    @Test fun lowersQualityBeforeShrinking() {
        val bytes = PhotoCompression.compressToLimit(MAX_BIRTH_PHOTO_BYTES, fakeJpeg(600_000))
        assertTrue(bytes.size <= MAX_BIRTH_PHOTO_BYTES)
        // 600 KB a calidad 85 → a calidad 65 ya cabe sin reducir el tamaño.
        assertEquals((600_000L * 65 / 85).toInt(), bytes.size)
    }

    @Test fun shrinksWhenQualityIsNotEnough() {
        val bytes = PhotoCompression.compressToLimit(MAX_BIRTH_PHOTO_BYTES, fakeJpeg(3_000_000))
        assertTrue(bytes.size <= MAX_BIRTH_PHOTO_BYTES)
    }

    @Test fun failsWithClearMessageWhenItCannotFit() {
        val error = assertThrows(IOException::class.java) {
            PhotoCompression.compressToLimit(MAX_BIRTH_PHOTO_BYTES) { _, _ -> ByteArray(MAX_BIRTH_PHOTO_BYTES + 1) }
        }
        assertEquals("No pudimos reducir la foto a 500 KB. Toma otra foto con mejor luz.", error.message)
    }

    @Test fun sha256IsLowercaseHexLikeTheApiExpects() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PhotoCompression.sha256("abc".toByteArray()))
        assertTrue(Regex("^[0-9a-f]{64}$").matches(PhotoCompression.sha256(ByteArray(10))))
    }
}
