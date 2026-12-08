package com.arete.app.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.CompletableDeferred

/**
 * HU-54: respaldo con el QR impreso del arete. Abre [QrScanActivity] sobre la pantalla actual y
 * espera lo que devuelva; el contenido se interpreta igual que el del sticker NFC ([TagPayload]).
 */
class QrLectorArete(
    context: Context,
    private val activity: () -> Activity?
) : LectorArete {
    private val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    override val isAvailable: Boolean get() = hasCamera

    override suspend fun read(): ReadResult {
        val screen = activity() ?: return ReadResult.Failure(NfcLectorArete.NO_SCREEN_MESSAGE)
        val pending = QrScanResults.begin()
        return try {
            screen.startActivity(Intent(screen, QrScanActivity::class.java))
            pending.await()
        } finally {
            QrScanResults.clear(pending)
        }
    }
}

/** Entrega el resultado de la pantalla de escaneo a la lectura que la abrió. */
object QrScanResults {
    private var pending: CompletableDeferred<ReadResult>? = null

    @Synchronized fun begin(): CompletableDeferred<ReadResult> {
        pending?.complete(ReadResult.Failure(CANCELLED_MESSAGE))
        return CompletableDeferred<ReadResult>().also { pending = it }
    }

    @Synchronized fun complete(result: ReadResult) { pending?.complete(result) }

    @Synchronized fun clear(deferred: CompletableDeferred<ReadResult>) { if (pending === deferred) pending = null }

    const val CANCELLED_MESSAGE = "Lectura cancelada."
}
