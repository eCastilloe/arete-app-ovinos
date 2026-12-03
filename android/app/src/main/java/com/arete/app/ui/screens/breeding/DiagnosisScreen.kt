package com.arete.app.ui.screens.breeding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton

/** HU-38 · "Diagnóstico de preñez": cada empadre en curso se marca gestante o vacía. */
@Composable
fun DiagnosisScreen(onBack: () -> Unit, model: DiagnosisViewModel = viewModel(factory = DiagnosisViewModel.Factory)) {
    val state by model.state.collectAsState()
    DiagnosisContent(state, model::diagnose, model::load, onBack)
}

@Composable
internal fun DiagnosisContent(state: DiagnosisState, onDiagnose: (BreedingEvent, Diagnosis) -> Unit,
    onReload: () -> Unit, onBack: () -> Unit) {
    var confirmEmpty by remember { mutableStateOf<BreedingEvent?>(null) }
    BackHandler(enabled = state.busyId != null) { /* Esperar la respuesta antes de salir. */ }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("diagnosis-list"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Diagnóstico de preñez", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            state.context?.let { Text(it.ranchName, style = MaterialTheme.typography.titleMedium) }
            if (state.loading) { CircularProgressIndicator(); Text("Consultando empadres…", style = MaterialTheme.typography.bodyLarge) }
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("diagnosis-notice")) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("diagnosis-error")) }
            if (!state.loading && state.context != null && state.events.isEmpty())
                Text("No hay empadres en curso para diagnosticar.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("diagnosis-empty"))
            state.events.forEach { event ->
                val busy = state.busyId == event.id
                Card(Modifier.fillMaxWidth().testTag("diagnosis-${event.folio}")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Arete ${event.folio}", style = MaterialTheme.typography.titleLarge)
                        Text("Empadre: ${event.startDate.format(BirthDateFormat)} · " +
                            (BreedingMethod.entries.firstOrNull { it.code == event.method }?.label ?: event.method),
                            style = MaterialTheme.typography.bodyLarge)
                        Text(probableBirthText(event), style = MaterialTheme.typography.bodyLarge)
                        Text(if (event.status == "gestante") "Estado: gestante" else "Estado: sin diagnosticar",
                            style = MaterialTheme.typography.bodyLarge)
                        if (event.status != "gestante")
                            AreteButton(if (busy) "Guardando…" else "Gestante", { onDiagnose(event, Diagnosis.PREGNANT) },
                                Modifier.testTag("diagnosis-pregnant-${event.folio}"), enabled = state.busyId == null && !state.reloadRequired)
                        AreteSecondaryButton("Vacía", { confirmEmpty = event },
                            Modifier.testTag("diagnosis-empty-${event.folio}"), enabled = state.busyId == null && !state.reloadRequired)
                    }
                }
            }
            if (!state.loading && state.busyId == null)
                AreteSecondaryButton("Actualizar", onReload, Modifier.testTag("diagnosis-reload"))
            AreteSecondaryButton("Volver", onBack, Modifier.testTag("diagnosis-back"), enabled = state.busyId == null)
        }
    }
    confirmEmpty?.let { event ->
        AlertDialog(onDismissRequest = { confirmEmpty = null }, containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("¿Marcar ${event.folio} como vacía?", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("Se cierra este empadre y se quitan sus avisos de parto. La hembra vuelve a Mantenimiento, salvo que todavía esté en lactancia.", style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { Button(onClick = { confirmEmpty = null; onDiagnose(event, Diagnosis.EMPTY) },
                modifier = Modifier.heightIn(min = 56.dp).testTag("diagnosis-empty-confirm")) { Text("Sí, vacía") } },
            dismissButton = { TextButton(onClick = { confirmEmpty = null }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Cancelar") } })
    }
}
