package com.arete.app.reader

/**
 * HU-54: elige el lector según la sesión. La sesión demo usa datos de ejemplo, así que sigue con
 * el lector simulado (HU-53); una sesión real lee el arete de verdad.
 */
class SessionLectorArete(
    private val isDemo: () -> Boolean,
    private val demo: LectorArete?,
    private val real: LectorArete?
) : LectorArete {
    private val active: LectorArete? get() = if (isDemo()) demo else real

    override val isAvailable: Boolean get() = active?.isAvailable == true

    override suspend fun read(): ReadResult =
        active?.read() ?: ReadResult.Failure(TagReader.UNAVAILABLE_MESSAGE)

    companion object {
        /**
         * NFC si el celular lo tiene, con el QR como respaldo; sin NFC, el QR es el lector principal
         * y no hay respaldo. Devuelve (principal, respaldo).
         */
        fun forSession(isDemo: () -> Boolean, simulated: LectorArete, nfc: LectorArete, qr: LectorArete): Pair<LectorArete, LectorArete> {
            val primary = if (nfc.isAvailable) nfc else qr
            val fallback = qr.takeIf { nfc.isAvailable }
            return SessionLectorArete(isDemo, simulated, primary) to SessionLectorArete(isDemo, null, fallback)
        }
    }
}
