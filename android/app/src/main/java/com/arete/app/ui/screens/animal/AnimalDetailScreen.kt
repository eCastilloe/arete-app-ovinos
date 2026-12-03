package com.arete.app.ui.screens.animal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.*
import com.arete.app.ui.screens.inventory.offlineNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun AnimalDetailScreen(onBack: () -> Unit, onHome: () -> Unit, onEdit: (String) -> Unit,
    refreshKey: Long = 0L, backLabel: String = "Volver al inventario",
    onDischarge: ((String) -> Unit)? = null, onGenealogy: ((String) -> Unit)? = null,
    onBirth: ((String) -> Unit)? = null, onWeigh: ((String) -> Unit)? = null, onWean: ((String) -> Unit)? = null, notice: String? = null,
    viewModel: AnimalDetailViewModel = viewModel(factory = AnimalDetailViewModel.Factory)) {
    val state by viewModel.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, viewModel) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.reload() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refreshKey) { if (refreshKey != 0L) viewModel.reload() }
    AnimalDetailContent(state, viewModel::reload, onBack, onHome, onEdit, backLabel, onDischarge, onGenealogy,
        onRetryWeights = viewModel::reloadWeights, onBirth = onBirth, onWeigh = onWeigh, onWean = onWean, notice = notice)
}

@Composable
internal fun AnimalDetailContent(state: AnimalDetailState, onRetry: () -> Unit, onBack: () -> Unit,
    onHome: () -> Unit, onEdit: (String) -> Unit, backLabel: String = "Volver al inventario",
    onDischarge: ((String) -> Unit)? = null, onGenealogy: ((String) -> Unit)? = null,
    onRetryWeights: () -> Unit = {}, onBirth: ((String) -> Unit)? = null, onWeigh: ((String) -> Unit)? = null, onWean: ((String) -> Unit)? = null, notice: String? = null) {
    val detail = state.detail
    val scroll = rememberScrollState()
    Scaffold(bottomBar = {
        Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            AreteSecondaryButton(backLabel, onBack, Modifier.testTag("detail-back"))
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(scroll).testTag("detail-scroll").padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Ficha del animal", style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() })
                when {
                    state.loading -> {
                        CircularProgressIndicator()
                        Text("Cargando ficha…", style = MaterialTheme.typography.bodyLarge)
                    }
                    state.error != null -> {
                        Text(state.error, color = AlertText, style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("detail-error"))
                        AreteButton("Intentar de nuevo", onRetry, Modifier.testTag("detail-retry"))
                    }
                    detail != null -> {
                        val animal = detail.animal
                        val form = animal.form
                        val female = form.sex == AnimalSex.FEMALE
                        val ink = if (female) FemaleText else MaleText
                        Text(detail.ranchName, style = MaterialTheme.typography.titleMedium)
                        if (detail.isDemo) Text("Modo de prueba · datos de ejemplo", style = MaterialTheme.typography.bodySmall)
                        // HU-42: sin señal la ficha sale de la copia guardada del rancho.
                        offlineNotice(detail.savedOfflineAt)?.let { Text(it, color = AlertText,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("detail-offline")) }
                        // HU-34: resultado del pesaje recién guardado (en línea o en el celular).
                        notice?.let { Text(it, style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("detail-notice")) }
                        if (detail.pendingSync) Text("Pendiente de enviar: se guardó en el celular y se enviará cuando haya señal.",
                            color = AlertText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("detail-pending"))
                        Column(Modifier.fillMaxWidth().background(if (female) FemaleBackground else MaleBackground,
                            MaterialTheme.shapes.medium).testTag(if (female) "detail-female" else "detail-male").padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Arete ${form.folio}", color = ink, style = MaterialTheme.typography.displayMedium)
                            Text(if (female) "♀ Hembra" else "♂ Macho", color = ink, style = MaterialTheme.typography.titleMedium)
                            Text("${form.breed.ifBlank { "Raza sin registrar" }} · ${form.color.ifBlank { "Color sin registrar" }}", color = ink, style = MaterialTheme.typography.bodyLarge)
                            val age = animalAge(parseBirthDate(form.birthDate), state.onDate)?.label ?: "Edad no disponible"
                            Text(if (form.approximateDate && age != "Edad no disponible") "$age (aproximada)" else age,
                                color = ink, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("detail-age"))
                            Text("Nacimiento: ${form.birthDate.ifBlank { "Sin registrar" }}", color = ink,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (form.siniiga.isNotBlank()) Text("SINIIGA ${form.siniiga}", color = Ink,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth().background(Siniiga).padding(12.dp))
                        // HU-34: "Pesar" pide permiso de captura (no de edición) y va arriba para verse sin desplazarse.
                        if (onWeigh != null && detail.canCapture && !detail.isDemo && animal.situation == AnimalSituation.ACTIVE &&
                            !animal.isDeleted && !animal.isExternal)
                            AreteButton("Pesar", { onWeigh(animal.id) }, Modifier.testTag("detail-weigh"))
                        // HU-35: "Confirmar destete" solo para crías lactantes y con permiso de captura.
                        if (onWean != null && detail.canCapture && !detail.isDemo && canWean(animal))
                            AreteSecondaryButton("Confirmar destete", { onWean(animal.id) }, Modifier.testTag("detail-wean"))
                        DetailValue("Categoría", form.category.label)
                        DetailValue("Situación", animal.situation.label)
                        if (female) DetailValue("Estado reproductivo", form.reproductiveState)
                        else DetailValue("Destino", form.destination)
                        DetailValue("Último peso", detail.displayWeightKg
                            ?.let { "${decimal(it)} kg${if (detail.usesBirthWeight) " (al nacer)" else ""}" } ?: "Sin pesaje")
                        if (!female) DetailValue("Circunferencia testicular", animal.lastTesticularCircumferenceCm
                            ?.takeIf { it.isFinite() && it > 0 && it < 60 }?.let { "${decimal(it)} cm" } ?: "Sin registrar",
                            Modifier.testTag("detail-circumference"))
                        if (!female && animal.lastTesticularCircumferenceCm != null && detail.circumferenceDate != null)
                            DetailValue("Fecha de la medición", runCatching { java.time.LocalDate.parse(detail.circumferenceDate).format(BirthDateFormat) }.getOrDefault("Sin registrar"))
                        if (state.weights != AnimalWeightsState.Hidden) {
                            HorizontalDivider(color = Line)
                            WeightsSection(state.weights, onRetryWeights)
                        }
                        HorizontalDivider(color = Line)
                        Text("Foto", style = MaterialTheme.typography.titleLarge)
                        DetailPhoto(form.photoPath)
                        if (form.photoPath != null && !detail.isDemo) Text("Foto guardada en este celular", style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(color = Line)
                        Text("Origen y registro", style = MaterialTheme.typography.titleLarge)
                        DetailValue("Motivo de ingreso", detail.entryReasonLabel)
                        DetailValue("Madre", detail.motherLabel)
                        DetailValue("Semental", detail.fatherLabel)
                        DetailValue("Tipo de parto", form.birthType)
                        DetailValue("Concepción", form.conception)
                        DetailValue("Registro UNO", form.registration)
                        DetailValue("ADN", form.dna)
                        DetailValue("Criador", form.breeder)
                        DetailValue("Propietario actual", form.owner)
                        if (form.notes.isNotBlank()) DetailValue("Notas", form.notes)
                        // HU-25: "Registrar parto" es la acción principal de una hembra activa (docs/05, pantalla 03).
                        // Pide permiso de captura, no de edición (HU-12): el servidor exige puede_capturar.
                        if (onBirth != null && detail.canCapture && female && animal.situation == AnimalSituation.ACTIVE &&
                            !animal.isDeleted && !animal.isExternal)
                            AreteButton("Registrar parto", { onBirth(animal.id) }, Modifier.testTag("detail-birth"))
                        if (detail.canEdit) AreteButton("Editar ficha", { onEdit(animal.id) }, Modifier.testTag("detail-edit"))
                        // HU-22: la baja solo se ofrece con permiso de edición y a un animal activo del rancho.
                        val canDischarge = detail.canEdit && animal.situation == AnimalSituation.ACTIVE &&
                            !animal.isDeleted && !animal.isExternal
                        if (onDischarge != null && canDischarge)
                            AreteSecondaryButton("Dar de baja", { onDischarge(animal.id) }, Modifier.testTag("open-discharge"))
                        // HU-23: la familia es de consulta; también la ve quien no puede editar.
                        if (onGenealogy != null)
                            AreteSecondaryButton("Ver familia", { onGenealogy(animal.id) }, Modifier.testTag("detail-genealogy"))
                    }
                }
                AreteSecondaryButton("Ir a Inicio", onHome, Modifier.testTag("detail-home"))
            }
        }
    }
}

@Composable
private fun DetailValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value.ifBlank { "Sin registrar" }, style = MaterialTheme.typography.bodyLarge)
    }
}

/** HU-36: tabla de pesos y GDP por tramo, con los valores que calcula la API. */
@Composable
private fun WeightsSection(weights: AnimalWeightsState, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("weights-section"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pesos y ganancia diaria", style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() })
        when (weights) {
            AnimalWeightsState.Hidden -> Unit
            AnimalWeightsState.Loading -> Text("Cargando pesos…", style = MaterialTheme.typography.bodyLarge)
            AnimalWeightsState.Unavailable -> Text("El historial de pesos no está disponible en modo de prueba.",
                style = MaterialTheme.typography.bodyLarge)
            AnimalWeightsState.Error -> {
                Text("No pudimos cargar los pesos.", color = AlertText,
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("weights-error"))
                AreteSecondaryButton("Volver a cargar pesos", onRetry, Modifier.testTag("weights-retry"))
            }
            is AnimalWeightsState.Loaded -> WeightsTable(weights.history)
        }
    }
}

@Composable
internal fun WeightsTable(history: WeightHistory) {
    if (history.points.isEmpty()) {
        Text("Sin pesajes registrados.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("weights-empty"))
        return
    }
    DetailValue("GDP del nacimiento al destete", history.gdpBirthToWeaning?.let(::gdp)
        ?: "Sin dato: falta el peso al nacer o el destete", Modifier.testTag("weights-gdp-birth-weaning"))
    DetailValue("GDP del destete a los 150 días", history.gdpWeaningTo150?.let(::gdp)
        ?: "Sin dato: falta el destete o el peso a 150 días", Modifier.testTag("weights-gdp-weaning-150"))
    Text("Pesos registrados", style = MaterialTheme.typography.titleMedium)
    history.points.forEachIndexed { index, point ->
        Column(Modifier.fillMaxWidth().background(White, MaterialTheme.shapes.small).padding(12.dp)
            .testTag("weights-point-$index"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${weightTypeLabel(point.type)} · ${point.date.format(BirthDateFormat)}", style = MaterialTheme.typography.labelLarge)
            Text("${decimal(point.weightKg)} kg" + (point.ageDays?.let { " · ${it} ${if (it == 1) "día" else "días"} de edad" } ?: ""),
                style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (history.segments.isNotEmpty()) {
        Text("Ganancia entre pesajes", style = MaterialTheme.typography.titleMedium)
        history.segments.forEachIndexed { index, segment ->
            Column(Modifier.fillMaxWidth().background(White, MaterialTheme.shapes.small).padding(12.dp)
                .testTag("weights-segment-$index"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${weightTypeLabel(segment.fromType)} → ${weightTypeLabel(segment.toType)}",
                    style = MaterialTheme.typography.labelLarge)
                val change = (if (segment.gainKg >= 0) "+" else "−") + "${decimal(kotlin.math.abs(segment.gainKg))} kg"
                Text("${segment.days} ${if (segment.days == 1) "día" else "días"} · $change · " +
                    (segment.gdpKgPerDay?.let(::gdp) ?: "sin GDP (mismo día)"), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

private fun gdp(value: Double) = String.format(Locale.forLanguageTag("es-MX"), "%.3f kg/día", value)

@Composable
private fun DetailPhoto(path: String?) {
    val photo by produceState<Bitmap?>(null, path) {
        value = null
        value = withContext(Dispatchers.IO) {
            path?.let { runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(it, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1200) sample *= 2
                BitmapFactory.decodeFile(it, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull() }
        }
    }
    val bitmap = photo
    if (bitmap != null) Image(bitmap.asImageBitmap(), "Foto del animal",
        Modifier.fillMaxWidth().height(220.dp).testTag("detail-photo"))
    else Text(if (path == null) "Sin foto" else "Foto no disponible", style = MaterialTheme.typography.bodyLarge)
}

private fun decimal(number: Double) = String.format(Locale.forLanguageTag("es-MX"), "%.1f", number)
