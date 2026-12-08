package com.arete.app.reader

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** HU-54 en el dispositivo: ML Kit (sin internet) lee el QR impreso y la pantalla devuelve el resultado. */
@RunWith(AndroidJUnit4::class)
class QrReaderDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun decode(asset: String): List<String> {
        val bitmap = instrumentation.context.assets.open(asset).use(BitmapFactory::decodeStream)
        val scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
        try {
            return Tasks.await(scanner.process(InputImage.fromBitmap(bitmap, 0)), 20, TimeUnit.SECONDS).mapNotNull { it.rawValue }
        } finally { scanner.close() }
    }

    @Test fun printedQrGivesTheSameAnimalAsTheNfcSticker() {
        val values = decode("hu54_qr_arete.png")
        assertEquals(listOf("arete://animal/3f2b8c1e-9d4a-4e6b-8f00-1a2b3c4d5e6f"), values)
        assertEquals("3f2b8c1e-9d4a-4e6b-8f00-1a2b3c4d5e6f", values.firstNotNullOfOrNull(TagPayload::animalId))
    }

    @Test fun qrFromSomethingElseIsNotAnAnimal() {
        val values = decode("hu54_qr_ajeno.png")
        assertEquals(1, values.size)
        assertNull(values.firstNotNullOfOrNull(TagPayload::animalId))
    }

    @Test fun scannerOpensTheCameraAndCancelReturnsToTheRead() {
        // grantRuntimePermission(paquete, permiso) no existe en API 26; pm grant sí.
        instrumentation.uiAutomation.executeShellCommand("pm grant ${app.packageName} ${Manifest.permission.CAMERA}")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        val pending = QrScanResults.begin()
        ActivityScenario.launch(QrScanActivity::class.java).use {
            compose.waitForIdle()
            compose.onNodeWithTag("qr-instructions").assertExists()
            compose.onNodeWithTag("qr-preview").assertExists()
            compose.onNodeWithText("Cancelar").assertHeightIsAtLeast(56.dp).performClick()
            val result = runBlocking { withTimeout(5_000) { pending.await() } }
            assertEquals(ReadResult.Failure(QrScanResults.CANCELLED_MESSAGE), result)
        }
        QrScanResults.clear(pending)
    }

    @Test fun withoutNfcTheQrIsThePrimaryReader() = runBlocking {
        val hasNfc = app.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)
        val nfc = NfcLectorArete(app, { null })
        assertEquals(hasNfc, nfc.isAvailable)
        val qr = QrLectorArete(app, { null })
        val (primary, fallback) = SessionLectorArete.forSession({ false }, SimulatedLectorArete(0), nfc, qr)
        assertEquals(!hasNfc, !fallback.isAvailable)
        assertTrue(primary.isAvailable)
        // Sin pantalla a la vista no se intenta leer ni se cuelga.
        assertEquals(ReadResult.Failure(NfcLectorArete.NO_SCREEN_MESSAGE), primary.read())
    }
}
