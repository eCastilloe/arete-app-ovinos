package com.arete.app.ui.screens.breeding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton

/** HU-38 · "Registrar empadre": hembras, método, semental y fecha; al guardar muestra el parto probable de cada una. */
@Composable
fun BreedingScreen(onExit: () -> Unit, model: BreedingViewModel = viewModel(factory = BreedingViewModel.Factory)) {
    val state by model.state.collectAsState()
    BreedingContent(state, model::change, model::toggle, model::save, model::load, onExit)
}

@Composable
internal fun BreedingContent(state: BreedingState, onChange: (BreedingForm) -> Unit, onToggle: (String) -> Unit,
    onSave: () -> Unit, onReload: () -> Unit, onExit: () -> Unit) {
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    val editable = !state.loading && !state.saving && state.saved == null && !state.reloadRequired
    BackHandler(enabled = state.saving) { /* El servidor puede estar guardando: no se abandona a medias. */ }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("breeding-form"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Registrar empadre", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            if (state.loading) { CircularProgressIndicator(); Text("Consultando el rancho…", style = MaterialTheme.typography.bodyLarge) }
            val context = state.context
            val saved = state.saved
            context?.let { Text(it.ranchName, style = MaterialTheme.typography.titleMedium)
                Text("Requiere conexión a internet.", style = MaterialTheme.typography.bodySmall) }
            if (context != null && saved != null) {
                Text("Empadre guardado", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("breeding-done"))
                saved.forEach { event ->
                    Text("${event.folio} · ${probableBirthText(event)}", style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.heightIn(min = 40.dp).testTag("breeding-result-${event.folio}"))
                }
                AreteButton("Listo", onExit, Modifier.testTag("breeding-finish"))
            } else if (context != null) {
                val form = state.form
                Text("1. Hembras (${form.selected.size} elegidas)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(query, { query = it }, label = { Text("Buscar por arete", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("breeding-search"), singleLine = true,
                    enabled = editable, textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                val shown = context.females.filter { it.form.folio.contains(query.trim(), ignoreCase = true) }
                if (context.females.isEmpty()) Text("Este rancho no tiene hembras disponibles para empadre.", style = MaterialTheme.typography.bodyLarge)
                else if (shown.isEmpty()) Text("No hay hembras con ese arete.", style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("breeding-no-results"))
                shown.forEach { female ->
                    val checked = female.id in form.selected
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .toggleable(checked, enabled = editable, role = Role.Checkbox, onValueChange = { onToggle(female.id) })
                        .testTag("breeding-female-${female.form.folio}"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = editable)
                        Text("${female.form.folio}" + female.form.reproductiveState.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge)
                    }
                }
                state.errors[BreedingField.FEMALES]?.let { ErrorText(it) }

                Text("2. Método", style = MaterialTheme.typography.titleMedium)
                BreedingMethod.entries.forEach { method ->
                    Choice(method.label, form.method == method, editable, "breeding-method-${method.code}") {
                        onChange(form.copy(method = method, endDate = if (method == BreedingMethod.NATURAL) form.endDate else ""))
                    }
                }

                Text("3. Semental", style = MaterialTheme.typography.titleMedium)
                Choice("Externo o pajilla", form.sireId == null, editable, "breeding-sire-external") { onChange(form.copy(sireId = null)) }
                context.sires.forEach { sire ->
                    Choice("${sire.form.folio} (del rancho)", form.sireId == sire.id, editable, "breeding-sire-${sire.form.folio}") {
                        onChange(form.copy(sireId = sire.id, externalSire = ""))
                    }
                }
                if (form.sireId == null) OutlinedTextField(form.externalSire, { onChange(form.copy(externalSire = it)) },
                    label = { Text("Semental externo o pajilla (opcional)", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("breeding-external"), singleLine = true,
                    enabled = editable, textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                state.errors[BreedingField.SIRE]?.let { ErrorText(it) }

                Text("4. Fechas", style = MaterialTheme.typography.titleMedium)
                DateField("Fecha del empadre o servicio (dd/mm/aaaa)", "breeding-start", form.startDate, BreedingField.START, state, editable) {
                    onChange(form.copy(startDate = it))
                }
                if (form.method == BreedingMethod.NATURAL) DateField("Fin del empadre en grupo (opcional)", "breeding-end", form.endDate,
                    BreedingField.END, state, editable) { onChange(form.copy(endDate = it)) }

                AreteButton(when { state.saving -> "Guardando…"; form.selected.isEmpty() -> "Guardar empadre"
                    form.selected.size == 1 -> "Guardar empadre de 1 hembra"; else -> "Guardar empadre de ${form.selected.size} hembras" },
                    { focus.clearFocus(); onSave() }, Modifier.testTag("breeding-save"), enabled = editable)
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("breeding-error")) }
            if (!state.loading && !state.saving && (state.reloadRequired || state.context == null))
                AreteSecondaryButton("Actualizar", onReload, Modifier.testTag("breeding-reload"))
            if (!state.saving && state.saved == null) AreteSecondaryButton("Cancelar", { focus.clearFocus(); onExit() }, Modifier.testTag("breeding-cancel"))
        }
    }
}

@Composable
private fun ErrorText(message: String) =
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun DateField(label: String, tag: String, value: String, field: BreedingField, state: BreedingState, enabled: Boolean,
    onValue: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val message = state.errors[field]
    OutlinedTextField(value, onValue, label = { Text(label, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge, isError = message != null,
        supportingText = message?.let { { Text(it, style = MaterialTheme.typography.bodySmall) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}
