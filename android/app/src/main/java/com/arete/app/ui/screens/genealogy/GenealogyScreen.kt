package com.arete.app.ui.screens.genealogy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.AnimalSex
import com.arete.app.data.model.GenealogyAnimal
import com.arete.app.data.model.GenealogyChild
import com.arete.app.data.model.GenealogyParent
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.FemaleBackground
import com.arete.app.ui.theme.FemaleBorder
import com.arete.app.ui.theme.FemaleText
import com.arete.app.ui.theme.InkSecondary
import com.arete.app.ui.theme.Line
import com.arete.app.ui.theme.MaleBackground
import com.arete.app.ui.theme.MaleBorder
import com.arete.app.ui.theme.MaleText
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun GenealogyScreen(
    onBack: () -> Unit,
    onAnimalClick: (String) -> Unit,
    onBirthClick: ((String) -> Unit)? = null,
    viewModel: GenealogyViewModel = viewModel(factory = GenealogyViewModel.Factory)
) {
    val state by viewModel.state.collectAsState()
    GenealogyContent(state, onBack, onAnimalClick, viewModel::retry, onBirthClick)
}

@Composable
internal fun GenealogyContent(
    state: GenealogyUiState,
    onBack: () -> Unit,
    onAnimalClick: (String) -> Unit,
    onRetry: () -> Unit,
    onBirthClick: ((String) -> Unit)? = null
) {
    Scaffold(bottomBar = {
        AreteSecondaryButton("Volver a la ficha", onBack,
            Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).testTag("genealogy-back"))
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("genealogy-list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "title") {
                Text("Familia del animal", style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() })
            }
            when {
                state.isLoading -> item(key = "loading") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text("Consultando familia…", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                state.error != null -> item(key = "error") {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(state.error, style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("genealogy-error"))
                        if (state.canRetry) AreteButton("Reintentar", onRetry, Modifier.testTag("genealogy-retry"))
                    }
                }
                state.snapshot != null -> {
                    val snapshot = state.snapshot
                    item(key = "animal") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(snapshot.ranchName, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.testTag("genealogy-ranch"))
                            Text(if (snapshot.isDemo) "Datos de ejemplo · prueba local" else "Datos consultados del rancho · solo lectura",
                                style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                            FamilyAnimalLabel(snapshot.animal)
                        }
                    }
                    item(key = "mother") { ParentRow("Madre", "mother", snapshot.mother, onAnimalClick) }
                    item(key = "father") { ParentRow("Semental", "father", snapshot.father, onAnimalClick) }
                    item(key = "children-title") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Crías", style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.semantics { heading() }.testTag("genealogy-children-title"))
                            Text("Incluye las crías dadas de baja; sus fichas se conservan.",
                                style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
                        }
                    }
                    if (snapshot.births.isEmpty() && snapshot.ungroupedChildren.isEmpty()) item(key = "empty") {
                        Text("No hay crías registradas para este animal.", style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("genealogy-empty"))
                    }
                    snapshot.births.forEach { birth ->
                        item(key = "birth-${birth.id}") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Parto del ${birth.date.format(FamilyDateFormat)}",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.semantics { heading() }.testTag("genealogy-birth-${birth.id}"))
                                // HU-27: el detalle bloqueado del parto (no existe en modo demo).
                                if (onBirthClick != null && !snapshot.isDemo)
                                    AreteSecondaryButton("Ver parto", { onBirthClick(birth.id) }, Modifier.testTag("genealogy-birth-open-${birth.id}"))
                            }
                        }
                        items(birth.children, key = { "birth-${birth.id}-child-${it.key}" }) { child ->
                            ChildRow(child, onAnimalClick)
                        }
                    }
                    if (snapshot.ungroupedChildren.isNotEmpty()) {
                        item(key = "ungrouped-title") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Crías sin parto vinculado", style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.semantics { heading() })
                                Text("El parentesco está registrado, pero no hay un parto vinculado disponible.",
                                    style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
                            }
                        }
                        items(snapshot.ungroupedChildren, key = { "ungrouped-${it.id}" }) { animal ->
                            FamilyAnimalRow(animal, onAnimalClick, "genealogy-child-${animal.id}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParentRow(title: String, key: String, parent: GenealogyParent, onAnimalClick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (parent.animal != null) {
            FamilyAnimalLabel(parent.animal)
            AreteSecondaryButton("Abrir ficha · ${parent.animal.folio}", { onAnimalClick(parent.animal.id) },
                Modifier.testTag("genealogy-parent-$key"))
        } else {
            Text(parent.label, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("genealogy-parent-$key-text"))
        }
        HorizontalDivider(color = Line)
    }
}

@Composable
private fun ChildRow(child: GenealogyChild, onAnimalClick: (String) -> Unit) {
    if (child.animal != null) {
        FamilyAnimalRow(child.animal, onAnimalClick, "genealogy-child-${child.animal.id}")
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("genealogy-child-${child.key}-text")) {
            Text("Cría ${child.order} · ${if (child.sex == AnimalSex.FEMALE) "♀ Hembra" else "♂ Macho"}",
                style = MaterialTheme.typography.titleMedium)
            Text(if (child.bornAlive) "Sin ficha disponible" else "Nació sin vida · sin ficha individual",
                style = MaterialTheme.typography.bodyLarge)
            HorizontalDivider(color = Line)
        }
    }
}

@Composable
private fun FamilyAnimalRow(animal: GenealogyAnimal, onAnimalClick: (String) -> Unit, tag: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FamilyAnimalLabel(animal)
        AreteSecondaryButton("Abrir ficha · ${animal.folio}", { onAnimalClick(animal.id) }, Modifier.testTag(tag))
        HorizontalDivider(color = Line)
    }
}

@Composable
private fun FamilyAnimalLabel(animal: GenealogyAnimal) {
    val female = animal.sex == AnimalSex.FEMALE
    val ink = if (female) FemaleText else MaleText
    Column(Modifier.fillMaxWidth()
        .background(if (female) FemaleBackground else MaleBackground, MaterialTheme.shapes.small)
        .border(1.dp, if (female) FemaleBorder else MaleBorder, MaterialTheme.shapes.small)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(animal.folio, style = MaterialTheme.typography.headlineMedium, color = ink)
        Text("${if (female) "♀ Hembra" else "♂ Macho"} · ${animal.situation.label}",
            style = MaterialTheme.typography.bodyLarge, color = ink)
    }
}

private val FamilyDateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("es-MX"))
