package com.arete.app.ui.screens.animal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteSecondaryButton

@Composable
fun AnimalDischargeScreen(onBack: () -> Unit, onSaved: () -> Unit,
    model: AnimalDischargeViewModel = viewModel(factory = AnimalDischargeViewModel.Factory)) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.saved) { if (state.saved) onSaved() }
    AnimalDischargeContent(state, model::change, model::requestConfirmation, model::confirm,
        model::dismissConfirmation, model::load, onBack)
}

@Composable
internal fun AnimalDischargeContent(state: DischargeState, onChange: (DischargeForm) -> Unit,
    onReview: () -> Unit, onConfirm: () -> Unit, onDismiss: () -> Unit, onReload: () -> Unit, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    BackHandler(enabled = state.saving) { /* The request can already be committed on the server. */ }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("discharge-form"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Dar de baja", style = MaterialTheme.typography.headlineLarge)
            if (state.loading) { CircularProgressIndicator(); Text("Consultando la ficha…") }
            state.context?.let { context ->
                Text("Folio ${context.animal.form.folio}", style = MaterialTheme.typography.titleLarge)
                Text(context.ranchName, style = MaterialTheme.typography.bodyLarge)
                if (context.isDemo) Text("Datos de ejemplo · guardado solo en este dispositivo")
                if (!context.canDischarge) Text(if (!context.canEdit) "Solo tienes permiso de consulta."
                    else "Este animal ya está dado de baja: ${context.animal.situation.label}.", style = MaterialTheme.typography.bodyLarge)
                else {
                    Text("Motivo de la baja", style = MaterialTheme.typography.titleMedium)
                    DischargeType.entries.forEach { type ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(state.form.type == type,
                            enabled = !state.saving && !state.saved, role = Role.RadioButton,
                            onClick = { focus.clearFocus(); onChange(state.form.copy(type = type)) })
                            .testTag("discharge-type-${type.name}"), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = state.form.type == type, onClick = null)
                            Text(type.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    state.errors["type"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    DischargeField("Fecha (dd/mm/aaaa)", "date", state.form.date, state,
                        { onChange(state.form.copy(date = it)) })
                    DischargeField("Causa", "cause", state.form.cause, state, { onChange(state.form.copy(cause = it)) })
                    DischargeField("Observaciones", "notes", state.form.notes, state, { onChange(state.form.copy(notes = it)) }, false)
                    Text("La ficha y los pesajes se conservan. El animal dejará de aparecer entre los activos.", style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = { focus.clearFocus(); onReview() },
                        shape = RoundedCornerShape(12.dp),
                        enabled = !state.saving && !state.saved && !state.reloadRequired,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("discharge-review"),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text(if (state.saving) "Guardando baja…" else "Revisar baja", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("discharge-error")) }
            if (!state.loading && !state.saving && (state.reloadRequired || state.context == null))
                AreteSecondaryButton("Actualizar ficha", onReload)
            if (!state.saving) AreteSecondaryButton("Volver a la ficha", { focus.clearFocus(); onBack() })
        }
    }
    if (state.confirming) AlertDialog(onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("Confirmar baja", style = MaterialTheme.typography.headlineMedium) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Folio ${state.context?.animal?.form?.folio} · ${state.form.type?.label} · ${state.form.date}")
            Text("El animal saldrá del inventario activo. Su ficha, pesajes e historial se conservan y podrás consultarlos en Bajas.")
        } },
        confirmButton = { Button(onClick = onConfirm, shape = RoundedCornerShape(12.dp), modifier = Modifier.heightIn(min = 56.dp).testTag("discharge-confirm"),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Confirmar baja") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 56.dp)) { Text("Cancelar") } })
}

@Composable
private fun DischargeField(label: String, key: String, value: String, state: DischargeState,
    onValue: (String) -> Unit, singleLine: Boolean = true) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onValueChange = onValue, label = { Text(label, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("discharge-$key"),
        enabled = !state.saving && !state.saved, singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodyLarge, isError = key in state.errors,
        supportingText = state.errors[key]?.let { message -> ({ Text(message, style = MaterialTheme.typography.bodySmall) }) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}
