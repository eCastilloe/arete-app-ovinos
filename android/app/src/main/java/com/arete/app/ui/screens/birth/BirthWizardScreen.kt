package com.arete.app.ui.screens.birth

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.AreteApplication
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.components.MinTouchHeight
import com.arete.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Acciones del asistente; agrupadas para que la pantalla se pueda probar sin ViewModel. */
data class BirthWizardActions(
    val onMotherFolio: (String) -> Unit = {},
    val onDate: (String) -> Unit = {},
    /** "Hoy" (0) o "Ayer" (1): la fecha sin escribirla (RNF-04). */
    val onDaysAgo: (Int) -> Unit = {},
    val onSire: (String?) -> Unit = {},
    val onMethod: (ConceptionMethod?) -> Unit = {},
    val onLambCount: (Int) -> Unit = {},
    val onLamb: (Int, LambDraft) -> Unit = { _, _ -> },
    val onCamera: () -> Unit = {},
    val onGallery: () -> Unit = {},
    val onRemovePhoto: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onEditStep: (BirthStep) -> Unit = {},
    val onSave: () -> Unit = {},
    val onReload: () -> Unit = {},
    val onExit: () -> Unit = {},
    val onDone: () -> Unit = {}
)

@Composable
fun BirthWizardScreen(onExit: () -> Unit, onDone: (savedBirthId: String?) -> Unit,
    model: BirthWizardViewModel = viewModel(factory = BirthWizardViewModel.Factory)) {
    val state by model.state.collectAsState()
    val app = LocalContext.current.applicationContext as AreteApplication
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.attachPhoto(it.toString()) } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) cameraUri?.let(model::attachPhoto)
        cameraUri = null
    }
    BirthWizardContent(state, BirthWizardActions(
        onMotherFolio = model::changeMotherFolio, onDate = model::changeDate, onDaysAgo = model::pickDaysAgo, onSire = model::changeSire,
        onMethod = model::changeMethod, onLambCount = model::changeLambCount, onLamb = model::changeLamb,
        onCamera = { runCatching {
            val uri = app.container.animalPhotoStore.cameraUri()
            cameraUri = uri.toString()
            camera.launch(uri)
        }.onFailure { model.photoError() } },
        onGallery = { runCatching { gallery.launch(arrayOf("image/*")) }.onFailure { model.photoError() } },
        onRemovePhoto = model::removePhoto, onNext = model::next, onBack = model::back, onEditStep = model::editStep,
        onSave = model::save, onReload = model::load, onExit = onExit,
        // HU-26/27: un parto que ya está en el servidor abre su detalle bloqueado.
        onDone = { onDone(state.receipt?.takeIf { !it.simulated && !it.queued }?.id) }))
}

@Composable
internal fun BirthWizardContent(state: BirthWizardState, actions: BirthWizardActions) {
    val focus = LocalFocusManager.current
    val context = state.context
    // Atrás del sistema regresa un paso; durante el guardado no se sale (la petición ya pudo llegar).
    BackHandler(enabled = state.saving || (state.step != BirthStep.MOTHER && state.receipt == null)) {
        if (!state.saving) actions.onBack()
    }
    Scaffold(bottomBar = {
        Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (context != null && state.editable) {
                if (state.step == BirthStep.SUMMARY)
                    AreteButton(if (state.saving) "Guardando parto…" else birthSaveLabel(state.form.lambs.size),
                        { focus.clearFocus(); actions.onSave() }, Modifier.testTag("birth-save"), enabled = state.canSave)
                else
                    AreteButton("Siguiente", { focus.clearFocus(); actions.onNext() }, Modifier.testTag("birth-next"),
                        enabled = !state.photoBusy && (state.step != BirthStep.PHOTO || state.form.photo != null))
            }
            if (!state.saving) {
                if (state.step == BirthStep.MOTHER || context == null || state.receipt != null)
                    AreteSecondaryButton("Volver a la ficha", { focus.clearFocus(); actions.onExit() }, Modifier.testTag("birth-exit"))
                else AreteSecondaryButton("Atrás", { focus.clearFocus(); actions.onBack() }, Modifier.testTag("birth-back"))
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(20.dp).testTag("birth-wizard"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Registrar parto", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
                when {
                    state.loading -> { CircularProgressIndicator(); Text("Consultando el rancho…", style = MaterialTheme.typography.bodyLarge) }
                    context == null -> {
                        state.error?.let { Text(it, color = AlertText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-error")) }
                        AreteButton("Intentar de nuevo", actions.onReload, Modifier.testTag("birth-retry"))
                    }
                    else -> {
                        Text("Paso ${state.step.ordinal + 1} de ${BirthStep.entries.size} · ${state.step.title}",
                            style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("birth-step"))
                        Text(context.ranchName, style = MaterialTheme.typography.bodyLarge, color = InkSecondary)
                        if (context.simulatedSave) Notice("Simulación: este parto no se envía al servidor ni se guarda en el inventario.", "birth-simulated")
                        if (!context.canCapture) Text("No tienes permiso de captura en este rancho; no puedes registrar partos.",
                            style = MaterialTheme.typography.bodyLarge, color = AlertText, modifier = Modifier.testTag("birth-read-only"))
                        else when (state.step) {
                            BirthStep.MOTHER -> MotherStep(state, context, actions)
                            BirthStep.DATE_AND_SIRE -> DateAndSireStep(state, context, actions)
                            BirthStep.LAMBS -> LambsStep(state, actions)
                            BirthStep.PHOTO -> PhotoStep(state, actions)
                            BirthStep.SUMMARY -> SummaryStep(state, context, actions)
                        }
                        state.error?.let { Text(it, color = AlertText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-error")) }
                    }
                }
            }
        }
    }
    // Tocar fuera del diálogo y el botón no deben regresar dos pantallas (sacarían también la ficha).
    var closed by remember { mutableStateOf(false) }
    val close = { if (!closed) { closed = true; actions.onDone() } }
    state.receipt?.let { receipt ->
        AlertDialog(onDismissRequest = close, containerColor = Paper, modifier = Modifier.testTag("birth-receipt"),
            title = { Text(when {
                receipt.simulated -> "Parto capturado (simulación)"
                receipt.queued -> "Guardado en el celular"
                else -> "Parto guardado y bloqueado"
            }, modifier = Modifier.testTag("birth-receipt-title")) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Parto ${receipt.birthType.lowercase()} de la ${receipt.motherFolio}: ${receipt.bornCount} " +
                    "${if (receipt.bornCount == 1) "cría" else "crías"}. ${liveLambsSummary(receipt.liveCount)}.", style = MaterialTheme.typography.bodyLarge)
                when {
                    receipt.simulated -> Text("No se guardó en el servidor ni en el inventario: es una prueba de la pantalla.",
                        style = MaterialTheme.typography.bodyLarge)
                    // CU-05 7a: sin señal queda pendiente y se envía solo (HU-42).
                    receipt.queued -> Text("No hay señal. El parto y su foto se enviarán solos cuando el celular tenga conexión.",
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-receipt-queued"))
                    else -> {
                        if (receipt.lambFolios.isNotEmpty()) Text("Crías en el inventario: ${receipt.lambFolios.joinToString(", ")}",
                            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-receipt-folios"))
                        Text("Ya no se puede modificar. Si hay un error, solo la Asociación puede corregirlo.",
                            style = MaterialTheme.typography.bodyLarge)
                        if (receipt.photoPending) Text("La foto todavía no se sube; se enviará sola cuando haya buena señal.",
                            style = MaterialTheme.typography.bodyLarge, color = AlertText, modifier = Modifier.testTag("birth-receipt-photo-pending"))
                    }
                }
            } },
            confirmButton = { TextButton(onClick = close, modifier = Modifier.heightIn(min = MinTouchHeight).testTag("birth-receipt-ok")) {
                Text(if (!receipt.simulated && !receipt.queued) "Ver el parto" else "Volver a la ficha",
                    style = MaterialTheme.typography.labelLarge) } })
    }
}

@Composable
private fun MotherStep(state: BirthWizardState, context: BirthContext, actions: BirthWizardActions) {
    val mother = context.byId(state.form.motherId)
    Text("¿Quién parió?", style = MaterialTheme.typography.titleMedium)
    mother?.let { AnimalCard(it, Modifier.testTag("birth-mother-card")) }
    WizardField("Folio de la madre", state.form.motherFolio, actions.onMotherFolio, "birth-mother-folio",
        state.errors[BirthField.MOTHER], enabled = state.editable)
    Text("Si no es esta hembra, escribe el folio de la madre.", style = MaterialTheme.typography.bodyLarge, color = InkSecondary)
}

@Composable
private fun DateAndSireStep(state: BirthWizardState, context: BirthContext, actions: BirthWizardActions) {
    val dateError = state.errors[BirthField.DATE]
    WizardField("Fecha del parto (dd/mm/aaaa)", state.form.date, actions.onDate, "birth-date", dateError, enabled = state.editable)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AreteSecondaryButton("Hoy", { actions.onDaysAgo(0) }, Modifier.weight(1f).testTag("birth-date-today"), enabled = state.editable)
        AreteSecondaryButton("Ayer", { actions.onDaysAgo(1) }, Modifier.weight(1f).testTag("birth-date-yesterday"), enabled = state.editable)
    }
    Text("Solo se registran partos del mes en curso.", style = MaterialTheme.typography.bodyLarge, color = InkSecondary)
    // CU-05 3a: fuera de ventana se explica cómo pedir el alta a la Asociación (RN-05).
    if (dateError?.startsWith("Fuera de la ventana") == true)
        Notice("Cómo pedir el alta a la Asociación: avisa a tu técnico con el folio de la madre, la fecha del parto y la foto. " +
            "Ellos lo registran desde el panel como alta extemporánea.", "birth-window-help")

    Text("Semental", style = MaterialTheme.typography.titleMedium)
    Choice("Sin registrar (externo o desconocido)", state.form.sireId == null, state.editable, "birth-sire-none") { actions.onSire(null) }
    context.sires.forEach { sire ->
        Choice("♂ ${sire.form.folio}" + sire.form.breed.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
            state.form.sireId == sire.id, state.editable, "birth-sire-${sire.id}") { actions.onSire(sire.id) }
    }
    if (context.sires.isEmpty()) Text("No hay sementales activos en este rancho.", style = MaterialTheme.typography.bodyLarge, color = InkSecondary)
    state.errors[BirthField.SIRE]?.let { FieldError(it, "birth-sire-error") }

    Text("Método de concepción", style = MaterialTheme.typography.titleMedium)
    Choice("Sin registrar", state.form.method == null, state.editable, "birth-method-none") { actions.onMethod(null) }
    ConceptionMethod.entries.forEach { method ->
        Choice(method.label, state.form.method == method, state.editable, "birth-method-${method.name}") { actions.onMethod(method) }
    }
}

@Composable
private fun LambsStep(state: BirthWizardState, actions: BirthWizardActions) {
    val count = state.form.lambs.size
    Text("Número de crías", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedButton({ actions.onLambCount(count - 1) }, enabled = state.editable && count > 1, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(MinTouchHeight).semantics { contentDescription = "Una cría menos" }.testTag("birth-lamb-minus"),
            contentPadding = PaddingValues(0.dp)) { Text("−", style = MaterialTheme.typography.headlineMedium) }
        Text("$count", style = MaterialTheme.typography.displayMedium, modifier = Modifier.testTag("birth-lamb-count"))
        OutlinedButton({ actions.onLambCount(count + 1) }, enabled = state.editable && count < MAX_LAMBS, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(MinTouchHeight).semantics { contentDescription = "Una cría más" }.testTag("birth-lamb-plus"),
            contentPadding = PaddingValues(0.dp)) { Text("+", style = MaterialTheme.typography.headlineMedium) }
        Text("Parto ${birthTypeLabel(count).lowercase()}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("birth-type"))
    }
    state.errors[BirthField.LAMBS]?.let { FieldError(it, "birth-lambs-error") }
    state.form.lambs.forEachIndexed { index, lamb ->
        Column(Modifier.fillMaxWidth().background(White, MaterialTheme.shapes.medium).border(1.dp, Line, MaterialTheme.shapes.medium)
            .padding(16.dp).testTag("birth-lamb-$index"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Cría ${index + 1}", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SexOption("♀ Hembra", lamb.sex == AnimalSex.FEMALE, AnimalSex.FEMALE, state.editable, "birth-lamb-$index-female",
                    Modifier.weight(1f)) { actions.onLamb(index, lamb.copy(sex = AnimalSex.FEMALE)) }
                SexOption("♂ Macho", lamb.sex == AnimalSex.MALE, AnimalSex.MALE, state.editable, "birth-lamb-$index-male",
                    Modifier.weight(1f)) { actions.onLamb(index, lamb.copy(sex = AnimalSex.MALE)) }
            }
            WizardField("Peso al nacer (kg)", lamb.weightKg, { actions.onLamb(index, lamb.copy(weightKg = it)) },
                "birth-lamb-$index-weight", state.errors[BirthField.lambWeight(index)], enabled = state.editable, keyboard = KeyboardType.Decimal)
            WizardField("Color", lamb.color, { actions.onLamb(index, lamb.copy(color = it)) },
                "birth-lamb-$index-color", state.errors[BirthField.lambColor(index)], enabled = state.editable)
            Row(Modifier.fillMaxWidth().heightIn(min = MinTouchHeight)
                .toggleable(lamb.alive, enabled = state.editable, role = Role.Switch) { actions.onLamb(index, lamb.copy(alive = it)) }
                .testTag("birth-lamb-$index-alive"), verticalAlignment = Alignment.CenterVertically) {
                Text(if (lamb.alive) "Nació viva" else "Nació muerta", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = lamb.alive, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun PhotoStep(state: BirthWizardState, actions: BirthWizardActions) {
    Text("Foto de las crías con la madre", style = MaterialTheme.typography.titleMedium)
    Text("Es obligatoria: sin foto no se puede guardar el parto.", style = MaterialTheme.typography.bodyLarge, color = InkSecondary)
    val photo = state.form.photo
    if (photo != null) {
        PhotoPreview(photo.path)
        Text("Foto lista · ${formatKb(photo.sizeBytes)} (máximo 500 KB)", style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("birth-photo-ready"))
        AreteSecondaryButton("Quitar foto", actions.onRemovePhoto, Modifier.testTag("birth-photo-remove"), enabled = state.editable && !state.photoBusy)
    }
    if (state.photoBusy) Text("Preparando foto…", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-photo-busy"))
    AreteButton(if (photo == null) "Tomar foto" else "Tomar otra foto", actions.onCamera, Modifier.testTag("birth-photo-camera"),
        enabled = state.editable && !state.photoBusy)
    AreteSecondaryButton("Elegir de la galería", actions.onGallery, Modifier.testTag("birth-photo-gallery"), enabled = state.editable && !state.photoBusy)
    state.errors[BirthField.PHOTO]?.let { FieldError(it, "birth-photo-error") }
}

@Composable
private fun SummaryStep(state: BirthWizardState, context: BirthContext, actions: BirthWizardActions) {
    val form = state.form
    val mother = context.byId(form.motherId)
    SummaryValue("Madre", mother?.form?.folio ?: form.motherFolio, "birth-summary-mother")
    SummaryValue("Fecha", form.date, "birth-summary-date")
    SummaryValue("Semental", context.byId(form.sireId)?.form?.folio ?: "Sin registrar", "birth-summary-sire")
    SummaryValue("Método", form.method?.label ?: "Sin registrar", "birth-summary-method")
    SummaryValue("Tipo de parto", "${birthTypeLabel(form.lambs.size)} · ${form.lambs.size} ${if (form.lambs.size == 1) "cría" else "crías"}", "birth-summary-type")
    form.lambs.forEachIndexed { index, lamb ->
        val weight = parseLambWeight(lamb.weightKg)?.let { "%.1f kg".format(java.util.Locale.forLanguageTag("es-MX"), it) } ?: "sin peso"
        Text("Cría ${index + 1} · ${if (lamb.sex == AnimalSex.FEMALE) "♀ Hembra" else "♂ Macho"} · $weight" +
            lamb.color.trim().takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty() + " · ${if (lamb.alive) "Viva" else "Muerta"}",
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-summary-lamb-$index"))
    }
    // CA-06.6
    Text(liveLambsSummary(form.liveLambs), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("birth-summary-live"))
    form.photo?.let { PhotoPreview(it.path) }
    // HU-25: el resumen advierte del candado antes de confirmar (RN-04).
    Column(Modifier.fillMaxWidth().background(AlertBackground, MaterialTheme.shapes.medium).padding(16.dp).testTag("birth-summary-lock"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Una vez guardado no podrás modificarlo", style = MaterialTheme.typography.titleLarge, color = AlertText)
        Text("Revisa los datos. Si después encuentras un error, solo la Asociación puede corregir el parto.",
            style = MaterialTheme.typography.bodyLarge, color = AlertText)
    }
    if (state.editable) {
        Text("¿Algo está mal?", style = MaterialTheme.typography.titleMedium)
        listOf(BirthStep.MOTHER to "Cambiar madre", BirthStep.DATE_AND_SIRE to "Cambiar fecha o semental",
            BirthStep.LAMBS to "Cambiar crías", BirthStep.PHOTO to "Cambiar foto").forEach { (step, label) ->
            TextButton({ actions.onEditStep(step) }, Modifier.fillMaxWidth().heightIn(min = MinTouchHeight).testTag("birth-edit-${step.name}")) {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AnimalCard(animal: AnimalRecord, modifier: Modifier = Modifier) {
    val female = animal.form.sex == AnimalSex.FEMALE
    Column(modifier.fillMaxWidth().background(if (female) FemaleBackground else MaleBackground, MaterialTheme.shapes.medium).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(animal.form.folio, style = MaterialTheme.typography.displayMedium, color = if (female) FemaleText else MaleText)
        // CA-N04.3: el color siempre va con texto.
        Text("${if (female) "♀ Hembra" else "♂ Macho"} · ${situationLabel(animal)}" +
            animal.form.breed.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
            style = MaterialTheme.typography.bodyLarge, color = if (female) FemaleText else MaleText)
    }
}

@Composable
private fun SexOption(label: String, selected: Boolean, sex: AnimalSex, enabled: Boolean, tag: String,
                      modifier: Modifier, onClick: () -> Unit) {
    val female = sex == AnimalSex.FEMALE
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.heightIn(min = MinTouchHeight)
        .background(if (selected) (if (female) FemaleBackground else MaleBackground) else White, shape)
        .border(if (selected) 3.dp else 1.dp, if (selected) (if (female) FemaleBorder else MaleBorder) else Line, shape)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (female) FemaleText else MaleText)
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = MinTouchHeight)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun WizardField(label: String, value: String, onValue: (String) -> Unit, tag: String, error: String?,
                        enabled: Boolean, keyboard: KeyboardType = KeyboardType.Text) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onValueChange = onValue, label = { Text(label, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.fillMaxWidth().heightIn(min = MinTouchHeight).testTag(tag), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge, isError = error != null,
        supportingText = error?.let { message -> ({ Text(message, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("$tag-error")) }) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}

@Composable
private fun SummaryValue(label: String, value: String, tag: String) {
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Notice(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = Ink,
        modifier = Modifier.fillMaxWidth().background(Siniiga.copy(alpha = 0.35f), MaterialTheme.shapes.small).padding(12.dp).testTag(tag))
}

@Composable
private fun FieldError(text: String, tag: String) {
    Text(text, color = AlertText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag(tag))
}

@Composable
private fun PhotoPreview(path: String) {
    val photo by produceState<Bitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
    }
    photo?.let { Image(it.asImageBitmap(), "Foto de las crías con la madre", Modifier.fillMaxWidth().height(200.dp).testTag("birth-photo-preview")) }
}
