package com.arete.app.ui.screens.sabana

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModel
import com.arete.app.AreteApplication
import com.arete.app.data.local.SabanaFileStore
import com.arete.app.data.model.SabanaReady
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SabanaDestination(onBack: () -> Unit, viewModel: SabanaViewModel = viewModel(factory = SabanaViewModel.Factory),
    fileActions: SabanaFileActionsViewModel = viewModel()) {
    val context = LocalContext.current
    val container = (context.applicationContext as AreteApplication).container
    val scope = rememberCoroutineScope()
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SabanaFileStore.MIME)) { uri ->
        val ready = fileActions.pendingSave
        fileActions.pendingSave = null
        if (uri != null && ready != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { container.sabanaFileStore.save(ready, uri) }
                viewModel.reportFileAction("Archivo guardado en el lugar que elegiste.")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { viewModel.reportFileAction("No se pudo guardar. Comprueba tu sesión y el lugar elegido.")
            } finally { fileActions.busy = false }
        } else {
            fileActions.busy = false
            viewModel.reportFileAction(if (uri == null) "Guardado cancelado." else
                "El archivo no se pudo guardar tras reiniciar la app. Vuelve a generarlo y guardarlo.")
        }
    }
    SabanaScreen(onBack = onBack, viewModel = viewModel, onSave = { ready ->
        if (!fileActions.busy) scope.launch {
            fileActions.busy = true
            try {
                container.sabanaFileStore.ensureCurrent(ready)
                fileActions.pendingSave = ready
                saver.launch(ready.document.fileName)
            } catch (e: CancellationException) { fileActions.busy = false; throw e
            } catch (e: Exception) { fileActions.pendingSave = null; fileActions.busy = false; viewModel.reportFileAction("No se pudo abrir el guardado. Vuelve a generar el archivo.") }
        }
    }, onShare = { ready ->
        if (!fileActions.busy) scope.launch {
            fileActions.busy = true
            try {
                val intent = withContext(Dispatchers.IO) { container.sabanaFileStore.shareIntent(ready) }
                container.sabanaFileStore.ensureCurrent(ready)
                context.startActivity(Intent.createChooser(intent, "Compartir la Sábana"))
                // Abrir el selector no significa que el usuario haya enviado el archivo.
                viewModel.reportFileAction("Elige una aplicación para compartir el archivo.")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { viewModel.reportFileAction("No se pudo abrir Compartir. Comprueba tu sesión y vuelve a intentarlo.")
            } finally { fileActions.busy = false }
        }
    })
}

// Sobrevive a rotaciones mientras el selector del sistema está abierto; los bytes no van en Bundle.
class SabanaFileActionsViewModel : ViewModel() {
    var pendingSave: SabanaReady? = null
    var busy = false
}
