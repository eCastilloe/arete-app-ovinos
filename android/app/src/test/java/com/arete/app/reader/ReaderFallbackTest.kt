package com.arete.app.reader

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/** HU-54: QR como respaldo del NFC y lector según la sesión. */
class ReaderFallbackTest {
    private val id = "3f2b8c1e-9d4a-4e6b-8f00-1a2b3c4d5e6f"

    private class Reader(override var isAvailable: Boolean = true, val answer: suspend () -> ReadResult) : LectorArete {
        var reads = 0
        var cancelled = false
        override suspend fun read(): ReadResult {
            reads++
            try { return answer() } catch (e: kotlinx.coroutines.CancellationException) { cancelled = true; throw e }
        }
    }

    @Test fun qrTakesOverWhileNfcIsWaiting() = runBlocking<Unit> {
        val nfc = Reader { awaitCancellation() }
        val qr = Reader { ReadResult.Success(id) }
        val reader = TagReader(nfc, this, qr)
        assertTrue(reader.hasFallback)

        reader.readTag()
        yield()
        assertEquals(ReaderState.Reading, reader.state.value)
        reader.readFallback()?.join()

        assertTrue("La espera del NFC se apaga al pasar al QR", nfc.cancelled)
        assertEquals(ReaderState.Found(id), reader.state.value)
    }

    @Test fun nfcErrorCanBeFollowedByQr() = runBlocking<Unit> {
        val nfc = Reader { ReadResult.Failure(NfcLectorArete.NFC_OFF_MESSAGE) }
        val reader = TagReader(nfc, this, Reader { ReadResult.Success(id) })
        reader.readTag()?.join()
        assertEquals(ReaderState.Error(NfcLectorArete.NFC_OFF_MESSAGE), reader.state.value)
        reader.readFallback()?.join()
        assertEquals(ReaderState.Found(id), reader.state.value)
    }

    @Test fun leavingTheScreenStopsTheWait() = runBlocking<Unit> {
        val nfc = Reader { awaitCancellation() }
        val reader = TagReader(nfc, this)
        assertFalse(reader.hasFallback)
        assertNull(reader.readFallback())
        val job = reader.readTag()
        yield()
        reader.cancel()
        job?.join()
        assertTrue(nfc.cancelled)
        assertEquals(ReaderState.Idle, reader.state.value)
    }

    @Test fun sessionPicksSimulatedForDemoAndNfcWithQrForRealSessions() = runBlocking<Unit> {
        var demo = true
        val simulated = Reader { ReadResult.Success("demo") }
        val nfc = Reader { ReadResult.Success("nfc") }
        val qr = Reader { ReadResult.Success("qr") }
        val (primary, fallback) = SessionLectorArete.forSession({ demo }, simulated, nfc, qr)

        assertEquals(ReadResult.Success("demo"), primary.read())
        assertFalse("La sesión demo no ofrece QR", fallback.isAvailable)
        demo = false
        assertEquals(ReadResult.Success("nfc"), primary.read())
        assertTrue(fallback.isAvailable)
        assertEquals(ReadResult.Success("qr"), fallback.read())
    }

    @Test fun withoutNfcTheQrIsThePrimaryReader() = runBlocking<Unit> {
        val nfc = Reader(isAvailable = false) { ReadResult.Success("nfc") }
        val qr = Reader { ReadResult.Success("qr") }
        val (primary, fallback) = SessionLectorArete.forSession({ false }, Reader { ReadResult.Success("demo") }, nfc, qr)
        assertEquals(ReadResult.Success("qr"), primary.read())
        assertFalse(fallback.isAvailable)
        assertEquals(0, nfc.reads)
    }

    @Test fun qrResultReachesTheReadThatOpenedTheScanner() = runBlocking<Unit> {
        val first = QrScanResults.begin()
        val second = QrScanResults.begin()
        // Una pantalla anterior que quedó abierta se cancela al abrir otra.
        assertEquals(ReadResult.Failure(QrScanResults.CANCELLED_MESSAGE), first.await())
        QrScanResults.complete(ReadResult.Success(id))
        assertEquals(ReadResult.Success(id), second.await())
        QrScanResults.clear(second)
        // Un resultado tardío, sin lectura pendiente, no cambia la que ya terminó.
        QrScanResults.complete(ReadResult.Success("tarde"))
        assertEquals(ReadResult.Success(id), second.await())
    }
}
