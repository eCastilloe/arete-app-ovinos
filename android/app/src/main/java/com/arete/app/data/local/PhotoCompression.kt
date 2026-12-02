package com.arete.app.data.local

import java.io.IOException
import java.security.MessageDigest

/**
 * CA-N01.3: busca la mejor foto que quepa en [maxBytes]. Primero baja la calidad JPEG y, si no
 * alcanza, reduce el lado mayor. [encode] recibe (lado mayor en px, calidad 0–100) y regresa los bytes.
 * Es pura para poder probarla sin Android; AnimalPhotoStore le pasa el Bitmap real.
 */
object PhotoCompression {
    val SIDES = listOf(1600, 1280, 1024, 800, 640)
    val QUALITIES = listOf(85, 75, 65, 55, 45)

    fun compressToLimit(maxBytes: Int, encode: (maxSide: Int, quality: Int) -> ByteArray): ByteArray {
        for (side in SIDES) for (quality in QUALITIES) {
            val bytes = encode(side, quality)
            if (bytes.isNotEmpty() && bytes.size <= maxBytes) return bytes
        }
        throw IOException("No pudimos reducir la foto a ${maxBytes / 1024} KB. Toma otra foto con mejor luz.")
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
