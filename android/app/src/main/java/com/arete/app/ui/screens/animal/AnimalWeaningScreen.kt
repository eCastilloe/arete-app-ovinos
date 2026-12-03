package com.arete.app.ui.screens.animal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import com.arete.app.data.repository.WeaningResult
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.*

/** HU-35 · "Confirmar destete": fecha, peso y destino (engorda, venta o recría) de una cría lactante. */
@Composable
fun AnimalWeaningScreen(onBack: () -> Unit, onSaved: (WeaningResult) -> Unit,
    model: AnimalWeaningViewModel = viewModel(factory = AnimalWeaningViewModel.Factory)) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.result) { state.result?.let(onSaved) }
    AnimalWeaningContent(state, model::change, model::save, model::load, onBack)
}

@Composable
internal fun AnimalWeaningContent(state: WeaningState, onChange: (WeaningForm) -> Unit, onSave: () -> Unit,
    onReload: () -> Unit, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    val kgFocus = remember { FocusRequester() }
    val editable = !state.saving && state.result == null && !state.reloadRequired
    BackHandler(enabled = state.saving) { /* El servidor puede estar guardando: no se abandona a medias. */ }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("weaning-form"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Confirmar destete", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            if (state.loading) { CircularProgressIndicator(); Text("Consultando la ficha…", style = MaterialTheme.typography.bodyLarge) }
            state.context?.let { context ->
                val animal = context.animal
                val male = animal.form.sex == AnimalSex.MALE
                val ink = if (male) MaleText else FemaleText
                Column(Modifier.fillMaxWidth().background(if (male) MaleBackground else FemaleBackground, MaterialTheme.shapes.medium)
                    .padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Arete ${animal.form.folio}", color = ink, style = MaterialTheme.typography.headlineMedium)
                    Text(if (male) "♂ Macho" else "♀ Hembra", color = ink, style = MaterialTheme.typography.titleMedium)
                    val age = parseBirthDate(state.form.date)?.let { animalAge(parseBirthDate(animal.form.birthDate), it) }
                    Text(age?.label?.let { "Edad al destete: $it" } ?: "Edad no disponible", color = ink,
                        style = MaterialTheme.typography.bodyLarge)
                }
                OutlinedTextField(state.form.weightKg, { onChange(state.form.copy(weightKg = it)) },
                    label = { Text("Peso al destete (kg)", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).focusRequester(kgFocus).testTag("weaning-kg"),
                    enabled = editable, singleLine = true, textStyle = MaterialTheme.typography.headlineMedium,
                    isError = WeaningField.WEIGHT in state.errors, supportingText = fieldError(state, WeaningField.WEIGHT),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                OutlinedTextField(state.form.date, { onChange(state.form.copy(date = it)) },
                    label = { Text("Fecha (dd/mm/aaaa)", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("weaning-date"),
                    enabled = editable, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge,
                    isError = WeaningField.DATE in state.errors, supportingText = fieldError(state, WeaningField.DATE),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                Text("¿A dónde va la cría?", style = MaterialTheme.typography.titleMedium)
                destinationsFor(animal.form.sex).forEach { destination ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(state.form.destination == destination,
                        enabled = editable, role = Role.RadioButton, onClick = { onChange(state.form.copy(destination = destination)) })
                        .testTag("weaning-destination-${destination.code}"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = state.form.destination == destination, onClick = null, enabled = editable)
                        Text(destination.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                state.errors[WeaningField.DESTINATION]?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                val kg = state.form.weightKg.trim()
                AreteButton(when { state.saving -> "Guardando…"; kg.isEmpty() -> "Confirmar destete"; else -> "Confirmar destete a $kg kg" },
                    { focus.clearFocus(); onSave() }, Modifier.testTag("weaning-save"), enabled = editable)
                LaunchedEffect(Unit) { kgFocus.requestFocus() }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("weaning-error")) }
            if (!state.loading && !state.saving && (state.reloadRequired || state.context == null))
                AreteSecondaryButton("Actualizar", onReload, Modifier.testTag("weaning-reload"))
            if (!state.saving) AreteSecondaryButton("Volver a la ficha", { focus.clearFocus(); onBack() },
                Modifier.testTag("weaning-back"))
        }
    }
}

private fun fieldError(state: WeaningState, field: WeaningField): (@Composable () -> Unit)? {
    val message = state.errors[field] ?: return null
    return { Text(message, style = MaterialTheme.typography.bodySmall) }
}
