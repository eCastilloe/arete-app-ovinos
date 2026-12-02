package com.arete.app.ui.screens.sabana

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.SabanaReady
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton

@Composable
fun SabanaScreen(
    onBack: () -> Unit,
    onSave: (SabanaReady) -> Unit,
    onShare: (SabanaReady) -> Unit,
    viewModel: SabanaViewModel = viewModel(factory = SabanaViewModel.Factory)
) {
    val state by viewModel.state.collectAsState()
    SabanaContent(state, viewModel::changeFrom, viewModel::changeTo,
        viewModel::changeIncludeInactive, viewModel::generate, viewModel::load, onBack, onSave, onShare)
}

@Composable
internal fun SabanaContent(
    state: SabanaUiState,
    onFrom: (String) -> Unit,
    onTo: (String) -> Unit,
    onIncludeInactive: (Boolean) -> Unit,
    onGenerate: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onSave: (SabanaReady) -> Unit,
    onShare: (SabanaReady) -> Unit
) {
    Scaffold(bottomBar = {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
            AreteSecondaryButton("Volver a Inicio", onBack, Modifier.testTag("sabana-back"))
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("sabana-form"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Generar Sábana", style = MaterialTheme.typography.headlineLarge)
            Text("Descarga el Excel de tu rancho para guardarlo o compartirlo.",
                style = MaterialTheme.typography.bodyLarge)
            state.context?.let { context ->
                Text(context.ranchName, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("sabana-ranch"))
                if (context.isDemo) Text("Archivo de prueba · no contiene animales reales",
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("sabana-demo"))
            }
            if (state.isLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Consultando tu rancho…", style = MaterialTheme.typography.bodyLarge)
            }
            if (!state.isOnline && !state.isLoading) Text(SabanaViewModel.OFFLINE_MESSAGE,
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("sabana-offline"))
            if (state.context?.canExport != true || state.sessionInvalidated) ErrorMessage(state.error)
            if (!state.isLoading && state.context == null && !state.sessionInvalidated) {
                AreteButton("Reintentar", onRetry, Modifier.testTag("sabana-retry"))
            }
            if (state.context?.canExport == false) {
                Text("No tienes permiso para exportar en este rancho.",
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("sabana-no-permission"))
            }
            if (state.context?.canExport == true && !state.sessionInvalidated) {
                Text("Fechas de nacimiento", style = MaterialTheme.typography.titleMedium)
                Text("Deja ambas fechas vacías para incluir todas.",
                    style = MaterialTheme.typography.bodyMedium)
                DateField("Desde", state.from, onFrom, "sabana-from", !state.isGenerating)
                DateField("Hasta", state.to, onTo, "sabana-to", !state.isGenerating)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("sabana-include-inactive")
                    .toggleable(state.includeInactive, enabled = !state.isGenerating,
                        role = Role.Checkbox, onValueChange = onIncludeInactive),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.includeInactive, onCheckedChange = null, enabled = !state.isGenerating)
                    Text("Incluir animales dados de baja", style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 8.dp))
                }
                Text("Incluye vendidos, muertos, desecho y transferidos.", style = MaterialTheme.typography.bodyMedium)
                if (state.isGenerating) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Preparando el archivo… Puede tardar un momento.", style = MaterialTheme.typography.bodyLarge)
                }
                ErrorMessage(state.error)
                AreteButton(when {
                    state.isGenerating -> "Preparando archivo…"
                    state.context.isDemo -> "Generar archivo de prueba"
                    else -> "Generar Sábana"
                }, onGenerate, Modifier.testTag("sabana-generate"),
                    enabled = !state.isGenerating && !state.isLoading && state.isOnline)
                state.ready?.let { ready ->
                    Text(if (ready.document.isDemo) "Archivo de prueba listo" else "Tu archivo está listo",
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("sabana-ready"))
                    Text(ready.document.fileName, style = MaterialTheme.typography.bodyMedium)
                    AreteSecondaryButton("Guardar archivo", { onSave(ready) }, Modifier.testTag("sabana-save"))
                    AreteSecondaryButton("Compartir archivo", { onShare(ready) }, Modifier.testTag("sabana-share"))
                }
            }
            state.actionMessage?.let { Text(it, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("sabana-action-message")) }
        }
    }
}

/**
 * Fecha de nacimiento con calendario (RNF-04: nada que teclear en campo). El valor sigue siendo
 * AAAA-MM-DD o vacío, igual que antes, para que el ViewModel y sus validaciones no cambien.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateField(label: String, value: String, onChange: (String) -> Unit, tag: String, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val date = runCatching { LocalDate.parse(value) }.getOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        AreteSecondaryButton(date?.format(DisplayFormat) ?: "Elegir fecha", { open = true },
            Modifier.testTag(tag).semantics { contentDescription = "Fecha de nacimiento: $label" }, enabled)
        if (date != null) AreteSecondaryButton("Quitar fecha \"$label\"", { onChange("") },
            Modifier.testTag("$tag-clear"), enabled)
    }
    if (open) {
        val today = LocalDate.now()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (date ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                // El DatePicker trabaja en UTC a medianoche: comparar con la fecha local de hoy.
                override fun isSelectableDate(utcTimeMillis: Long) =
                    Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() <= today
                override fun isSelectableYear(year: Int) = year <= today.year
            })
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString())
                    }
                    open = false
                }, modifier = Modifier.heightIn(min = 56.dp).testTag("sabana-date-ok")) {
                    Text("Aceptar", style = MaterialTheme.typography.labelLarge)
                }
            },
            dismissButton = {
                TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = 56.dp)) {
                    Text("Cancelar", style = MaterialTheme.typography.labelLarge)
                }
            },
            modifier = Modifier.testTag("sabana-date-dialog")
        ) { DatePicker(state = state, showModeToggle = false) }
    }
}

private val DisplayFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy")

@Composable
private fun ErrorMessage(error: String?) {
    error?.takeUnless { it == SabanaViewModel.OFFLINE_MESSAGE }?.let {
        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("sabana-error").semantics { liveRegion = LiveRegionMode.Polite })
    }
}
