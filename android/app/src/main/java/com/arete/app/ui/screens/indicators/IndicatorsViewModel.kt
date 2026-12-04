package com.arete.app.ui.screens.indicators

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.Indicators
import com.arete.app.data.repository.IndicatorsRepository
import com.arete.app.data.repository.IndicatorsUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class IndicatorsState(
    val loading: Boolean = true,
    val period: IndicatorPeriod = IndicatorPeriod.THIS_YEAR,
    val indicators: Indicators? = null,
    val error: String? = null
)

class IndicatorsViewModel(
    private val repository: IndicatorsRepository,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) }
) : ViewModel() {
    private val mutableState = MutableStateFlow(IndicatorsState())
    val state = mutableState.asStateFlow()
    private var loadingJob: Job? = null

    init { load(IndicatorPeriod.THIS_YEAR) }

    fun selectPeriod(period: IndicatorPeriod) {
        val current = mutableState.value
        if (period == current.period && !current.loading && current.error == null) return
        load(period)
    }

    fun reload() = load(mutableState.value.period)

    private fun load(period: IndicatorPeriod) {
        loadingJob?.cancel()
        // Se limpian los datos del periodo anterior para no mostrarlos bajo otro periodo.
        mutableState.value = IndicatorsState(loading = true, period = period)
        loadingJob = viewModelScope.launch {
            try {
                val (from, to) = period.range(today())
                val result = withContext(Dispatchers.IO) { repository.load(from, to) }
                mutableState.value = IndicatorsState(loading = false, period = period, indicators = result)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.value = IndicatorsState(loading = false, period = period, error =
                    if (e is IndicatorsUnavailableException) "Los indicadores no están disponibles en tu rancho."
                    else "No pudimos cargar los indicadores. Intenta de nuevo.")
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            IndicatorsViewModel(app.container.indicatorsRepository)
        } }
    }
}
