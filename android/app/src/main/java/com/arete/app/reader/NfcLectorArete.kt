package com.arete.app.reader

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * HU-54: lee el sticker NFC del arete con el modo lector de Android. Mientras espera, la
 * Activity visible recibe el arete y Android no lo manda a otra app. Al terminar, cancelar o
 * vencer el tiempo, el modo lector se apaga.
 */
class NfcLectorArete(
    context: Context,
    private val activity: () -> Activity?,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS
) : LectorArete {
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(context.applicationContext)

    /** El celular tiene NFC, aunque esté apagado: en ese caso la lectura explica cómo encenderlo. */
    override val isAvailable: Boolean get() = adapter != null

    override suspend fun read(): ReadResult {
        val nfc = adapter ?: return ReadResult.Failure(TagReader.UNAVAILABLE_MESSAGE)
        if (!nfc.isEnabled) return ReadResult.Failure(NFC_OFF_MESSAGE)
        val screen = activity() ?: return ReadResult.Failure(NO_SCREEN_MESSAGE)
        return withTimeoutOrNull(timeoutMillis) { waitForTag(nfc, screen) } ?: ReadResult.Failure(TIMEOUT_MESSAGE)
    }

    private suspend fun waitForTag(nfc: NfcAdapter, screen: Activity): ReadResult =
        suspendCancellableCoroutine { continuation ->
            val callback = NfcAdapter.ReaderCallback { tag ->
                val result = readTag(tag)
                screen.runOnUiThread { runCatching { nfc.disableReaderMode(screen) } }
                if (continuation.isActive) continuation.resume(result)
            }
            screen.runOnUiThread {
                runCatching { nfc.enableReaderMode(screen, callback, READER_FLAGS, null) }
                    .onFailure { if (continuation.isActive) continuation.resume(ReadResult.Failure(NO_SCREEN_MESSAGE)) }
            }
            continuation.invokeOnCancellation { screen.runOnUiThread { runCatching { nfc.disableReaderMode(screen) } } }
        }

    private fun readTag(tag: Tag): ReadResult {
        val ndef = Ndef.get(tag) ?: return ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE)
        val message = ndef.cachedNdefMessage ?: runCatching {
            ndef.connect()
            try { ndef.ndefMessage } finally { runCatching { ndef.close() } }
        }.getOrElse { return ReadResult.Failure(MOVED_MESSAGE) }
            ?: return ReadResult.Failure(TagPayload.NOT_ARETE_MESSAGE)
        return TagPayload.fromRecords(message.records.map { Triple(it.tnf, it.type, it.payload) })
    }

    companion object {
        const val NFC_OFF_MESSAGE = "El NFC está apagado. Actívalo en Ajustes o usa el código QR del arete."
        const val TIMEOUT_MESSAGE = "No se detectó ningún arete. Acerca la parte de atrás del celular al arete e intenta de nuevo."
        const val MOVED_MESSAGE = "Se movió el celular antes de terminar. Mantenlo junto al arete un momento."
        const val NO_SCREEN_MESSAGE = "No se pudo empezar la lectura. Intenta de nuevo."
        private const val DEFAULT_TIMEOUT_MILLIS = 30_000L
        private const val READER_FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
    }
}
