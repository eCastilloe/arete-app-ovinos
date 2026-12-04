package com.arete.app.ui.screens.breeding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.*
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
import java.time.LocalDate
import java.time.ZoneId

data class BreedingState(
    val loading: Boolean = true, val context: BreedingContext? = null, val form: BreedingForm = BreedingForm(),
    val errors: Map<BreedingField, String> = emptyMap(), val error: String? = null,
    val saving: Boolean = false, val saved: List<BreedingEvent>? = null, val reloadRequired: Boolean = false
)

/** HU-38 · empadre de una o varias hembras. Lo guardado se muestra con "Parto probable" por hembra. */
class BreedingViewModel(
    private val repository: BreedingRepository,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val mutableState = MutableStateFlow(BreedingState())
    val state = mutableState.asStateFlow()
    private var loading = false
    /** Rancho y sesión del formulario: una recarga fallida no debe borrar lo capturado. */
    private var formOwner: Pair<String, String>? = null

    init { load() }

    fun load() {
        if (loading || state.value.saving) return
        loading = true
        val previous = state.value
        mutableState.value = previous.copy(loading = true, context = null, saved = null, error = null, errors = emptyMap())
        viewModelScope.launch {
            try {
                val context = withContext(io) { repository.load() }
                val sameRanch = formOwner == (context.ranchId to context.sessionId)
                formOwner = context.ranchId to context.sessionId
                val previousForm = if (sameRanch) previous.form else BreedingForm()
                val form = previousForm.copy(
                    selected = previousForm.selected.intersect(context.females.map { it.id }.toSet()),
                    sireId = previousForm.sireId?.takeIf { id -> context.sires.any { it.id == id } },
                    startDate = previousForm.startDate.ifBlank { today().format(BirthDateFormat) })
                mutableState.value = state.value.copy(loading = false, context = context, form = form, reloadRequired = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(loading = false, context = null,
                    error = (e as? BreedingException)?.explanation ?: "No pudimos abrir el empadre. Revisa tu conexión e intenta de nuevo.",
                    reloadRequired = (e as? BreedingException)?.reloadRequired ?: false)
            } finally { loading = false }
        }
    }

    fun change(form: BreedingForm) {
        val current = state.value
        if (current.context == null || current.loading || current.saving || current.saved != null || current.reloadRequired) return
        mutableState.value = current.copy(form = form, errors = emptyMap(), error = null)
    }

    fun toggle(femaleId: String) {
        val form = state.value.form
        change(form.copy(selected = if (femaleId in form.selected) form.selected - femaleId else form.selected + femaleId))
    }

    fun save() {
        val current = state.value
        val context = current.context ?: return
        if (current.loading || current.saving || current.saved != null || current.reloadRequired) return
        val errors = validateBreeding(current.form, context.sires, today())
        if (errors.isNotEmpty()) {
            mutableState.value = current.copy(errors = errors, error = "Revisa los campos marcados.")
            return
        }
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                val events = withContext(io) { repository.save(context, current.form) }
                mutableState.value = state.value.copy(saving = false, saved = events)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(saving = false,
                    error = (e as? BreedingException)?.explanation ?: "No pudimos guardar el empadre. Conservamos lo escrito; intenta de nuevo.",
                    reloadRequired = (e as? BreedingException)?.reloadRequired ?: false)
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            BreedingViewModel(app.container.breedingRepository)
        } }
    }
}
