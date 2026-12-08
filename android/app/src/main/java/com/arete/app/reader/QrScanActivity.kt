package com.arete.app.reader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.AlertText
import com.arete.app.ui.theme.AreteTheme
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HU-54: cámara con ML Kit para el QR impreso del arete. El modelo va dentro de la app, así que
 * funciona sin señal. Un QR que no es de Arete no cierra la pantalla: se avisa y se sigue buscando.
 */
class QrScanActivity : ComponentActivity() {
    private val scanner: BarcodeScanner by lazy {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    }
    private val analysis: ExecutorService = Executors.newSingleThreadExecutor()
    private val delivered = AtomicBoolean(false)
    private var notArete by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AreteTheme {
                var allowed by remember {
                    mutableStateOf(ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                }
                val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (granted) allowed = true else deliver(ReadResult.Failure(NO_PERMISSION_MESSAGE))
                }
                LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
                Scaffold { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Escanear QR del arete", style = MaterialTheme.typography.headlineSmall)
                        Text("Apunta la cámara al código QR impreso en el arete.", style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("qr-instructions"))
                        if (notArete) Text(TagPayload.NOT_ARETE_MESSAGE, color = AlertText,
                            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("qr-not-arete"))
                        if (allowed) AndroidView(::startCamera, Modifier.fillMaxWidth().weight(1f).testTag("qr-preview"))
                        else Spacer(Modifier.weight(1f))
                        AreteSecondaryButton("Cancelar", { deliver(ReadResult.Failure(QrScanResults.CANCELLED_MESSAGE)) })
                    }
                }
            }
        }
    }

    private fun startCamera(context: android.content.Context): PreviewView {
        // SurfaceView: la vista previa no pasa por el OpenGL de la interfaz (en el emulador eso tumbaba la app).
        val view = PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
            val frames = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                .also { it.setAnalyzer(analysis, ::analyze) }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, frames)
            }.onFailure { deliver(ReadResult.Failure(NO_CAMERA_MESSAGE)) }
        }, ContextCompat.getMainExecutor(context))
        return view
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyze(frame: ImageProxy) {
        val image = frame.image ?: return frame.close()
        scanner.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
            .addOnSuccessListener { codes ->
                val values = codes.mapNotNull { it.rawValue }
                val found = values.firstNotNullOfOrNull(TagPayload::animalId)
                when {
                    found != null -> deliver(ReadResult.Success(found))
                    values.isNotEmpty() -> notArete = true
                }
            }
            .addOnCompleteListener { frame.close() }
    }

    /** Entrega una sola vez y cierra la pantalla. */
    private fun deliver(result: ReadResult) {
        if (!delivered.compareAndSet(false, true)) return
        QrScanResults.complete(result)
        runOnUiThread { finish() }
    }

    override fun onDestroy() {
        // Atrás o cerrar la pantalla cuenta como cancelar; girar el celular no.
        if (isFinishing) deliver(ReadResult.Failure(QrScanResults.CANCELLED_MESSAGE))
        scanner.close()
        analysis.shutdown()
        super.onDestroy()
    }

    companion object {
        const val NO_PERMISSION_MESSAGE = "Sin permiso de cámara no se puede leer el QR. Puedes darlo en Ajustes."
        const val NO_CAMERA_MESSAGE = "No se pudo abrir la cámara. Intenta de nuevo."
    }
}
