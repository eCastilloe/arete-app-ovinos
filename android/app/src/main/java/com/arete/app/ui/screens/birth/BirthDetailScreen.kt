package com.arete.app.ui.screens.birth

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.*
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.components.MinTouchHeight
import com.arete.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun BirthDetailScreen(onBack: () -> Unit, onAnimal: (String) -> Unit,
                      model: BirthDetailViewModel = viewModel(factory = BirthDetailViewModel.Factory)) {
    val state by model.state.collectAsState()
    BirthDetailContent(state, onBack, onAnimal, model::reload, model::reloadPhoto)
}

/**
 * HU-27 · Detalle de un parto guardado. A propósito no tiene acciones de editar ni de borrar
 * (CA-06.4): un parto bloqueado solo lo corrige la Asociación desde el panel (HU-28).
 */
@Composable
internal fun BirthDetailContent(state: BirthDetailState, onBack: () -> Unit, onAnimal: (String) -> Unit,
                                onRetry: () -> Unit, onRetryPhoto: () -> Unit) {
    Scaffold(bottomBar = {
        Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            AreteSecondaryButton("Volver", onBack, Modifier.testTag("birth-detail-back"))
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)
                .testTag("birth-detail"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val detail = state.detail
                Text(detail?.let { "Parto del ${it.date.format(BirthDateFormat)}" } ?: "Parto",
                    style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() }.testTag("birth-detail-title"))
                when {
                    state.loading -> { CircularProgressIndicator(); Text("Consultando el parto…", style = MaterialTheme.typography.bodyLarge) }
                    detail == null -> {
                        Text(state.error ?: "No pudimos consultar el parto.", color = AlertText, style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("birth-detail-error"))
                        AreteButton("Intentar de nuevo", onRetry, Modifier.testTag("birth-detail-retry"))
                    }
                    else -> Detail(detail, state.photo, onAnimal, onRetryPhoto)
                }
            }
        }
    }
}

@Composable
private fun Detail(detail: BirthDetail, photo: BirthPhotoState, onAnimal: (String) -> Unit, onRetryPhoto: () -> Unit) {
    // Candado (RN-04) y marcas de la Asociación (HU-28/HU-29).
    Column(Modifier.fillMaxWidth().background(AlertBackground, MaterialTheme.shapes.medium).padding(16.dp).testTag("birth-detail-lock"),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("🔒 Parto bloqueado", style = MaterialTheme.typography.titleLarge, color = AlertText)
        Text("No se puede modificar ni borrar. Si hay un error, solo la Asociación puede corregirlo.",
            style = MaterialTheme.typography.bodyLarge, color = AlertText)
    }
    val marks = detail.marks()
    if (marks.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        marks.forEach { mark ->
            Text(mark, style = MaterialTheme.typography.labelLarge, color = AlertText,
                modifier = Modifier.background(AlertBackground, MaterialTheme.shapes.small).padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("birth-detail-mark-$mark"))
        }
    }
    if (detail.status == BirthStatus.VOIDED) Text("La Asociación anuló este parto; se conserva para el historial.",
        style = MaterialTheme.typography.bodyLarge, color = AlertText, modifier = Modifier.testTag("birth-detail-voided"))

    LinkValue("Madre", detail.motherFolio, "birth-detail-mother") { onAnimal(detail.motherId) }
    Value("Tipo de parto", "${birthTypeLabel(detail.bornCount)} · ${detail.bornCount} ${if (detail.bornCount == 1) "cría" else "crías"}",
        "birth-detail-type")
    Text(liveLambsSummary(detail.liveCount), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("birth-detail-live"))

    Text("Crías", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    detail.lambs.forEach { lamb ->
        val female = lamb.sex == AnimalSex.FEMALE
        val open = lamb.lambId?.let { id -> { onAnimal(id) } }
        Column(Modifier.fillMaxWidth().heightIn(min = MinTouchHeight)
            .background(if (female) FemaleBackground else MaleBackground, MaterialTheme.shapes.medium)
            .then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
            .padding(12.dp).testTag("birth-detail-lamb-${lamb.order}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // CA-N04.3: el color va con texto.
            Text("Cría ${lamb.order} · ${if (female) "♀ Hembra" else "♂ Macho"} · ${if (lamb.alive) "Nació viva" else "Nació muerta"}",
                style = MaterialTheme.typography.labelLarge, color = if (female) FemaleText else MaleText)
            val weight = lamb.weightKg?.let { String.format(Locale.forLanguageTag("es-MX"), "%.1f kg al nacer", it) } ?: "Sin peso al nacer"
            Text(weight + (lamb.folio?.let { " · Folio $it" } ?: ""), style = MaterialTheme.typography.bodyLarge,
                color = if (female) FemaleText else MaleText)
            if (open != null) Text("Ver ficha", style = MaterialTheme.typography.bodyMedium, color = Agave)
        }
    }

    Text("Foto de las crías con la madre", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    when (photo) {
        BirthPhotoState.Loading -> Text("Cargando foto…", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-detail-photo-loading"))
        BirthPhotoState.Error -> {
            Text("No pudimos cargar la foto.", color = AlertText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("birth-detail-photo-error"))
            AreteSecondaryButton("Volver a cargar la foto", onRetryPhoto, Modifier.testTag("birth-detail-photo-retry"))
        }
        is BirthPhotoState.Shown -> when (val shown = photo.photo) {
            is BirthDetailPhoto.Remote -> PhotoImage(shown.bytes, null, onRetryPhoto)
            is BirthDetailPhoto.Pending -> {
                Text("La foto todavía se está subiendo; se enviará sola cuando haya señal.", style = MaterialTheme.typography.bodyLarge,
                    color = AlertText, modifier = Modifier.testTag("birth-detail-photo-pending"))
                shown.localPath?.let { PhotoImage(null, it, onRetryPhoto) }
            }
            BirthDetailPhoto.None -> Text("Este parto no tiene foto registrada.", style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("birth-detail-photo-none"))
        }
    }
}

@Composable
private fun Value(label: String, value: String, tag: String) {
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun LinkValue(label: String, value: String, tag: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = MinTouchHeight).border(1.dp, Line, MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = onClick).padding(12.dp).testTag(tag)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        Text("$value · Ver ficha", style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PhotoImage(bytes: ByteArray?, path: String?, onRetry: () -> Unit) {
    // Se decodifica al tamaño en que se muestra: una foto completa puede agotar la memoria
    // de un equipo de 2 GB (API 26). Si no se puede leer, se dice y se ofrece reintentar.
    val targetHeight = with(LocalDensity.current) { PhotoHeight.roundToPx() }
    val targetWidth = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    val bitmap by produceState<Result<Bitmap>?>(null, bytes, path) {
        value = withContext(Dispatchers.IO) {
            runCatching { requireNotNull(decodeSampled(bytes, path, targetWidth, targetHeight)) { "Foto ilegible" } }
        }
    }
    val result = bitmap ?: return Text("Cargando foto…", style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.testTag("birth-detail-photo-loading"))
    result.onSuccess {
        Image(it.asImageBitmap(), "Foto de las crías con la madre", Modifier.fillMaxWidth().height(PhotoHeight).testTag("birth-detail-photo"))
    }.onFailure {
        Text("No pudimos mostrar la foto.", color = AlertText, style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("birth-detail-photo-error"))
        AreteSecondaryButton("Volver a cargar la foto", onRetry, Modifier.testTag("birth-detail-photo-retry"))
    }
}

private val PhotoHeight = 240.dp

/** Lee solo las medidas y decodifica con el muestreo mínimo que cubre el área visible. */
internal fun decodeSampled(bytes: ByteArray?, path: String?, reqWidth: Int, reqHeight: Int): Bitmap? {
    fun decode(options: BitmapFactory.Options): Bitmap? = when {
        bytes != null -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        path != null -> BitmapFactory.decodeFile(path, options)
        else -> null
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= reqWidth && bounds.outHeight / (sample * 2) >= reqHeight) sample *= 2
    return decode(BitmapFactory.Options().apply { inSampleSize = sample })
}
