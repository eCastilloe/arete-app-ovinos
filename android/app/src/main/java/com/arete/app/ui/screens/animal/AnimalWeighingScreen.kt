package com.arete.app.ui.screens.animal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.arete.app.data.repository.WeighingResult
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.*

/** HU-34 · pantalla "Pesar" (wireframe 05): tipo sugerido, kg tipo báscula y aviso de edad antes de guardar. */
@Composable
fun AnimalWeighingScreen(onBack: () -> Unit, onSaved: (WeighingResult) -> Unit,
    model: AnimalWeighingViewModel = viewModel(factory = AnimalWeighingViewModel.Factory)) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.result) { state.result?.let(onSaved) }
    AnimalWeighingContent(state, model::change, model::save, model::confirmWarning, model::dismissWarning,
        model::load, onBack)
}

@Composable
internal fun AnimalWeighingContent(state: WeighingState, onChange: (WeighingForm) -> Unit, onSave: () -> Unit,
    onConfirmWarning: () -> Unit, onDismissWarning: () -> Unit, onReload: () -> Unit, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    val kgFocus = remember { FocusRequester() }
    val editable = !state.saving && state.result == null && !state.reloadRequired
    BackHandler(enabled = state.saving) { /* El servidor puede estar guardando: no se abandona a medias. */ }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp).testTag("weighing-form"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Pesar", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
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
                    Text(age?.label?.let { "Edad al pesar: $it" } ?: "Edad no disponible", color = ink,
                        style = MaterialTheme.typography.bodyLarge)
                }
                Text("Tipo de pesaje", style = MaterialTheme.typography.titleMedium)
                WeighingType.entries.forEach { type ->
                    val registered = type in state.registered
                    val label = type.label + when {
                        registered -> " · Ya registrado"
                        type == state.suggested && type != WeighingType.CONTROL -> " · Sugerido por la edad"
                        type == state.suggested -> " · Sugerido"
                        else -> ""
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(state.form.type == type,
                        enabled = editable && !registered, role = Role.RadioButton,
                        onClick = { onChange(state.form.copy(type = type)) })
                        .testTag("weighing-type-${type.code}"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = state.form.type == type, onClick = null, enabled = editable && !registered)
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                OutlinedTextField(state.form.weightKg, { onChange(state.form.copy(weightKg = it)) },
                    label = { Text("Peso (kg)", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).focusRequester(kgFocus).testTag("weighing-kg"),
                    enabled = editable, singleLine = true, textStyle = MaterialTheme.typography.headlineMedium,
                    isError = WeighingField.WEIGHT in state.errors, supportingText = fieldError(state, WeighingField.WEIGHT),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                WeighingTextField("Fecha (dd/mm/aaaa)", "weighing-date", state.form.date, WeighingField.DATE, state, editable,
                    KeyboardType.Text) { onChange(state.form.copy(date = it)) }
                if (male) WeighingTextField("Circunferencia testicular (cm, opcional)", "weighing-circumference",
                    state.form.circumferenceCm, WeighingField.CIRCUMFERENCE, state, editable, KeyboardType.Decimal) {
                    onChange(state.form.copy(circumferenceCm = it))
                }
                val kg = state.form.weightKg.trim()
                AreteButton(when { state.saving -> "Guardando…"; kg.isEmpty() -> "Guardar"; else -> "Guardar $kg kg" },
                    { focus.clearFocus(); onSave() }, Modifier.testTag("weighing-save"), enabled = editable)
                LaunchedEffect(Unit) { kgFocus.requestFocus() }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("weighing-error")) }
            if (!state.loading && !state.saving && (state.reloadRequired || state.context == null))
                AreteSecondaryButton("Actualizar", onReload, Modifier.testTag("weighing-reload"))
            state.context?.let { context ->
                HorizontalDivider(color = Line)
                Text("Pesos anteriores", style = MaterialTheme.typography.titleLarge)
                context.history?.let { WeightsTable(it) }
                    ?: Text("Sin señal no pudimos leer los pesos anteriores.", style = MaterialTheme.typography.bodyLarge)
            }
            if (!state.saving) AreteSecondaryButton("Volver a la ficha", { focus.clearFocus(); onBack() },
                Modifier.testTag("weighing-back"))
        }
    }
    state.warning?.let { warning ->
        AlertDialog(onDismissRequest = onDismissWarning, containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(warning, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("weighing-warning")) },
            text = { Text("El tipo ${state.form.type.label} se registra a los ${state.form.type.targetAgeDays} días de edad. " +
                "Puedes guardarlo de todos modos o elegir otro tipo.", style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { Button(onClick = onConfirmWarning, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 56.dp).testTag("weighing-warning-confirm")) { Text("Guardar de todos modos") } },
            dismissButton = { TextButton(onClick = onDismissWarning,
                modifier = Modifier.heightIn(min = 56.dp).testTag("weighing-warning-change")) { Text("Cambiar tipo") } })
    }
}

private fun fieldError(state: WeighingState, field: WeighingField): (@Composable () -> Unit)? {
    val message = state.errors[field] ?: return null
    return { Text(message, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun WeighingTextField(label: String, tag: String, value: String, field: WeighingField, state: WeighingState,
    enabled: Boolean, keyboard: KeyboardType, onValue: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onValue, label = { Text(label, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge, isError = field in state.errors, supportingText = fieldError(state, field),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}
