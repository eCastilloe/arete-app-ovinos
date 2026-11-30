package com.arete.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.arete.app.data.repository.RanchContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.util.Locale

/** Cabecera común a Inicio, Inventario y formularios. Cambiar invalida sus ViewModels. */
@Composable
fun RanchWorkspace(loggedIn: Boolean?, context: RanchContext?, choose: suspend (String) -> Unit,
    content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().then(if (loggedIn == true) Modifier.statusBarsPadding() else Modifier)) {
        if (loggedIn == true) RanchHeader(context, choose)
        Box(Modifier.weight(1f)) {
            key(loggedIn, context?.key, context?.ranch) { content() }
        }
    }
}

@Composable
private fun RanchHeader(context: RanchContext?, choose: suspend (String) -> Unit) {
    var open by remember(context?.key) { mutableStateOf(false) }
    var query by remember(context?.key) { mutableStateOf("") }
    var pending by remember(context?.key) { mutableStateOf<String?>(null) }
    var busy by remember(context?.key) { mutableStateOf(false) }
    var error by remember(context?.key) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Rancho activo", style = MaterialTheme.typography.labelMedium)
            Text(context?.ranch?.name ?: "Sin rancho asignado", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("active-ranch-name"))
            if (context?.canChoose == true) TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Cambiar rancho") }
        }
    }
    HorizontalDivider()
    if (open && context != null) AlertDialog(
        containerColor = MaterialTheme.colorScheme.background,
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Elegir rancho") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Al cambiar volverás al Inventario. Los cambios sin guardar se descartarán.")
                OutlinedTextField(value = query, onValueChange = { query = it }, enabled = !busy,
                    label = { Text("Buscar rancho") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val matches = context.ranches.filter { ranchSearch(it.name).contains(ranchSearch(query)) }
                if (matches.isEmpty()) Text("No hay ranchos con ese nombre.")
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(matches, key = { it.ranchId }) { ranch ->
                        TextButton(onClick = { pending = ranch.ranchId; error = null }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("ranch-option-${ranch.ranchId}")) {
                            Text((if (pending == ranch.ranchId) "✓ " else "") + ranch.name +
                                if (ranch.ranchId == context.ranch.ranchId) " (actual)" else "")
                        }
                    }
                }
                if (busy) Text("Comprobando acceso…")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(modifier = Modifier.heightIn(min = 56.dp), enabled = !busy && pending != null && pending != context.ranch.ranchId, onClick = {
                val target = pending ?: return@TextButton
                busy = true
                scope.launch {
                    try { choose(target); open = false }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "No se pudo cambiar. Revisa tu conexión y tu acceso al rancho e inténtalo de nuevo." }
                    finally { busy = false }
                }
            }) { Text("Usar este rancho") }
        },
        dismissButton = { TextButton(modifier = Modifier.heightIn(min = 56.dp), enabled = !busy, onClick = { open = false }) { Text("Cancelar") } }
    )
}

internal fun ranchSearch(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
    .replace("\\p{M}+".toRegex(), "").lowercase(Locale.ROOT)
