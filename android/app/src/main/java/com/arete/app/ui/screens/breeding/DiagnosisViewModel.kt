package com.arete.app.ui.screens.breeding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.BreedingEvent
import com.arete.app.data.model.Diagnosis
import com.arete.app.data.repository.BreedingContext
import com.arete.app.data.repository.BreedingException
import com.arete.app.data.repository.BreedingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DiagnosisState(
    val loading: Boolean = true, val context: BreedingContext? = null, val events: List<BreedingEvent> = emptyList(),
    val busyId: String? = null, val notice: String? = null, val error: String? = null, val reloadRequired: Boolean = false
)

/** HU-38 · diagnóstico de preñez: marcar gestante o vacía los empadres en curso. */
class DiagnosisViewModel(
    private val repository: BreedingRepository,
    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val mutableState = MutableStateFlow(DiagnosisState())
    val state = mutableState.asStateFlow()
    private var loading = false

    init { load() }

    fun load() {
        if (loading || state.value.busyId != null) return
        loading = true
        mutableState.value = state.value.copy(loading = true, context = null, events = emptyList(), notice = null, error = null)
        viewModelScope.launch {
            try {
                val (context, events) = withContext(io) { repository.load().let { it to repository.openEvents(it) } }
                mutableState.value = state.value.copy(loading = false, context = context, events = events, reloadRequired = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(loading = false, context = null, events = emptyList(),
                    error = (e as? BreedingException)?.explanation ?: "No pudimos abrir los empadres. Revisa tu conexión e intenta de nuevo.",
                    reloadRequired = (e as? BreedingException)?.reloadRequired ?: false)
            } finally { loading = false }
        }
    }

    fun diagnose(event: BreedingEvent, diagnosis: Diagnosis) {
        val current = state.value
        val context = current.context ?: return
        if (current.loading || current.busyId != null || current.reloadRequired || current.events.none { it.id == event.id }) return
        mutableState.value = current.copy(busyId = event.id, notice = null, error = null)
        viewModelScope.launch {
            try {
                val updated = withContext(io) { repository.diagnose(context, event.id, diagnosis) }
                val rest = state.value.events
                mutableState.value = state.value.copy(busyId = null,
                    events = if (diagnosis == Diagnosis.EMPTY) rest.filterNot { it.id == event.id }
                             else rest.map { if (it.id == event.id) updated else it },
                    notice = if (diagnosis == Diagnosis.EMPTY) "${event.folio} quedó vacía y se quitaron sus avisos de parto."
                             else "${event.folio} quedó gestante.")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(busyId = null,
                    error = (e as? BreedingException)?.explanation ?: "No pudimos guardar el diagnóstico. Intenta de nuevo.",
                    reloadRequired = (e as? BreedingException)?.reloadRequired ?: false)
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            DiagnosisViewModel(app.container.breedingRepository)
        } }
    }
}
