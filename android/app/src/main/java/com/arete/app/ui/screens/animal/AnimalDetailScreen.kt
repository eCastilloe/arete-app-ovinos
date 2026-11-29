package com.arete.app.ui.screens.animal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.ui.components.AreteSecondaryButton

/** Minimal entry point on main; HU-20 / PR #17 supplies the complete history tabs. */
@Composable
fun AnimalDetailScreen(animalId: String, onBack: () -> Unit, onDischarge: (String) -> Unit,
    model: AnimalDischargeViewModel = viewModel(factory = AnimalDischargeViewModel.Factory)) {
    val state by model.state.collectAsState()
    AnimalDetailContent(animalId, state, onBack, onDischarge, model::load)
}

@Composable
internal fun AnimalDetailContent(animalId: String, state: DischargeState, onBack: () -> Unit,
    onDischarge: (String) -> Unit, onReload: () -> Unit) {
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Ficha del animal", style = MaterialTheme.typography.headlineLarge)
            Text("Identificador: $animalId", style = MaterialTheme.typography.bodyLarge)
            if (state.loading) { CircularProgressIndicator(); Text("Consultando la ficha…") }
            state.context?.let { context ->
                Text("Folio ${context.animal.form.folio}", style = MaterialTheme.typography.titleLarge)
                Text(context.ranchName, style = MaterialTheme.typography.bodyLarge)
                Text("Situación: ${context.animal.situation.label}", style = MaterialTheme.typography.bodyLarge)
                if (context.isDemo) Text("Datos de ejemplo · guardado solo en este dispositivo")
                if (context.canDischarge) OutlinedButton(onClick = { onDischarge(context.animal.id) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("open-discharge"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("Dar de baja", style = MaterialTheme.typography.labelLarge)
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error); AreteSecondaryButton("Actualizar ficha", onReload) }
            AreteSecondaryButton("Volver", onBack)
        }
    }
}
