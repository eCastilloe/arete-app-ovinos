package com.arete.app.ui.screens.indicators

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arete.app.data.model.IndicatorValue
import com.arete.app.data.model.Indicators
import com.arete.app.ui.components.AreteButton
import com.arete.app.ui.components.AreteSecondaryButton
import com.arete.app.ui.theme.*
import java.time.format.DateTimeFormatter

@Composable
fun IndicatorsScreen(
    onBack: () -> Unit,
    viewModel: IndicatorsViewModel = viewModel(factory = IndicatorsViewModel.Factory)
) {
    val state by viewModel.state.collectAsState()
    IndicatorsContent(state, viewModel::selectPeriod, viewModel::reload, onBack)
}

@Composable
internal fun IndicatorsContent(
    state: IndicatorsState,
    onPeriod: (IndicatorPeriod) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Scaffold(bottomBar = {
        Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            AreteSecondaryButton("Volver a Inicio", onBack, Modifier.testTag("indicators-back"))
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .testTag("indicators-scroll").padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("Indicadores", style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() })
                PeriodSelector(state.period, onPeriod)
                val indicators = state.indicators
                when {
                    state.loading -> Text("Cargando indicadores…", style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("indicators-loading"))
                    state.error != null -> {
                        Text(state.error, style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("indicators-error"))
                        AreteButton("Reintentar", onRetry, Modifier.testTag("indicators-retry"))
                    }
                    indicators != null -> IndicatorCards(indicators)
                }
            }
        }
    }
}

@Composable
private fun PeriodSelector(selected: IndicatorPeriod, onSelect: (IndicatorPeriod) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Periodo", style = MaterialTheme.typography.titleMedium)
        IndicatorPeriod.values().toList().chunked(2).forEach { fila ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fila.forEach { period ->
                    val modifier = Modifier.weight(1f).testTag("period-${period.name}")
                        .semantics { this.selected = period == selected }
                    // El periodo elegido va relleno; los demás, con borde (botones de al menos 56 dp).
                    if (period == selected) AreteButton(period.label, { onSelect(period) }, modifier)
                    else AreteSecondaryButton(period.label, { onSelect(period) }, modifier)
                }
            }
        }
    }
}

@Composable
private fun IndicatorCards(indicators: Indicators) {
    Text(periodText(indicators), style = MaterialTheme.typography.bodyLarge, color = InkSecondary,
        modifier = Modifier.testTag("indicators-range"))
    IndicatorCard("% de preñez", indicators.pregnancy, pregnancyDetail(indicators.pregnancy), "card-pregnancy")
    IndicatorCard("% de partos", indicators.calving, calvingDetail(indicators.calving), "card-calving")
    IndicatorCard("Prolificidad", indicators.prolificacy, prolificacyDetail(indicators.prolificacy), "card-prolificacy")
    IndicatorCard("Mortalidad nacimiento–destete", indicators.mortality, mortalityDetail(indicators.mortality),
        "card-mortality", alert = indicators.mortalityAlert)
    IndicatorCard("Peso promedio al destete", indicators.weaningWeight, weightDetail(indicators.weaningWeight),
        "card-weight")
}

@Composable
private fun IndicatorCard(title: String, value: IndicatorValue, detail: String, tag: String, alert: Boolean = false) {
    val color = if (alert) AlertText else Ink
    Card(
        colors = CardDefaults.cardColors(containerColor = if (alert) AlertBackground else White),
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics(mergeDescendants = true) {}
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = color)
            Text(value.text,
                style = if (value.hasData) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineMedium,
                color = color)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = if (alert) AlertText else InkSecondary)
            if (alert) {
                // CA-10.4: icono y texto, no solo color. El icono es decorativo: el texto ya dice la alerta.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("mortality-alert")) {
                    Text("⚠", style = MaterialTheme.typography.headlineMedium, color = AlertText,
                        modifier = Modifier.clearAndSetSemantics { })
                    Text(MORTALITY_ALERT_TEXT, style = MaterialTheme.typography.labelLarge, color = AlertText)
                }
            }
        }
    }
}

internal const val MORTALITY_ALERT_TEXT = "Alerta: la mortalidad supera el 3 %. Revisa a tus crías."
private val DateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy")

internal fun periodText(i: Indicators) = "Del ${i.from.format(DateFormat)} al ${i.to.format(DateFormat)}"

internal fun pregnancyDetail(v: IndicatorValue) =
    if (v.hasData) "Preñadas: ${v.numerator.toInt()} de ${v.denominator} expuestas"
    else "No hay hembras expuestas en este periodo"

internal fun calvingDetail(v: IndicatorValue) =
    if (v.hasData) "Paridas: ${v.numerator.toInt()} de ${v.denominator} preñadas"
    else "No hay hembras preñadas en este periodo"

internal fun prolificacyDetail(v: IndicatorValue) =
    if (v.hasData) "Crías nacidas: ${v.numerator.toInt()} · Hembras paridas: ${v.denominator}"
    else "No hay partos en este periodo"

internal fun mortalityDetail(v: IndicatorValue) =
    if (v.hasData) "Crías muertas antes del destete: ${v.numerator.toInt()} de ${v.denominator} nacidas"
    else "No hay crías nacidas en este periodo"

internal fun weightDetail(v: IndicatorValue) =
    if (v.hasData) "Destetes registrados: ${v.denominator}"
    else "No hay destetes registrados en este periodo"
