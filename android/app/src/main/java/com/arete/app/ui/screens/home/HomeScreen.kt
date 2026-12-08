package com.arete.app.ui.screens.home

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.arete.app.ui.components.RanchActions
import com.arete.app.ui.screens.team.DemoTeamControls
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.reader.ReaderState
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.components.Sex
import com.arete.app.ui.components.SexChip

@Composable
fun HomeScreen(
    onInventory: () -> Unit = {},
    onTeam: () -> Unit = {},
    onIndicators: (() -> Unit)? = null,
    onAnimalRead: (animalId: String) -> Unit,
    onExport: () -> Unit = {},
    onBreeding: (() -> Unit)? = null,
    onDiagnosis: (() -> Unit)? = null,
    viewModel: HomeViewModel = viewModel(factory = HomeViewModel.Factory)
) {
    val pendingCount by viewModel.pendingCount.collectAsState()
    val access by viewModel.access.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel) { viewModel.refreshAccess() }
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshAccess() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val readerState by viewModel.readerState.collectAsState()
    // HU-54: al salir de Inicio no queda el NFC esperando un arete.
    DisposableEffect(viewModel) { onDispose { viewModel.stopReading() } }

    val syncStatus = when (pendingCount) {
        0 -> "Al día"
        1 -> "1 registro pendiente por subir"
        else -> "$pendingCount registros pendientes por subir"
    }

    LaunchedEffect(readerState) {
        val state = readerState
        if (state is ReaderState.Found) {
            onAnimalRead(state.animalId)
            viewModel.onAnimalOpened()
        }
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(text = "Arete", style = MaterialTheme.typography.headlineLarge)
            Text(text = syncStatus, style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SexChip(sex = Sex.FEMALE)
                SexChip(sex = Sex.MALE)
            }
            access?.let { Text(it.ranchName, style = MaterialTheme.typography.titleMedium) }

            val errorState = readerState as? ReaderState.Error
            if (errorState != null) {
                Text(
                    text = errorState.message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error
                )
            }
            AreteButton(
                text = if (readerState is ReaderState.Reading) "Leyendo arete…" else "Leer arete",
                onClick = viewModel::readTag,
                enabled = readerState !is ReaderState.Reading
            )
            // HU-54: con NFC, el QR impreso queda a un toque, también mientras se espera el arete.
            if (viewModel.hasQrFallback) {
                if (readerState is ReaderState.Reading) Text("Acerca la parte de atrás del celular al arete.",
                    style = MaterialTheme.typography.bodyLarge)
                AreteSecondaryButton(text = "Escanear QR del arete", onClick = viewModel::readQr)
            }
            if (access == null) AreteSecondaryButton("Consultar permisos", viewModel::refreshAccess)
            RanchActions(access, onInventory, onTeam, onExport = onExport, onBreeding = onBreeding, onDiagnosis = onDiagnosis,
                onIndicators = onIndicators)
            DemoTeamControls(viewModel.teamRepository)
            AreteSecondaryButton(text = "Cerrar sesión", onClick = viewModel::logout)
        }
    }
}
