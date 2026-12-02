package com.arete.app.ui.screens.animal

import androidx.lifecycle.*
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class DischargeState(val loading: Boolean = true, val context: DischargeContext? = null,
    val form: DischargeForm = DischargeForm(), val errors: Map<String, String> = emptyMap(),
    val error: String? = null, val confirming: Boolean = false, val saving: Boolean = false,
    val saved: Boolean = false, val reloadRequired: Boolean = false)

class AnimalDischargeViewModel(private val repository: AnimalDischargeRepository,
    private val savedState: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) }) : ViewModel() {
    private val animalId = savedState.get<String>("animalId").orEmpty()
    private val requestId = savedState.get<String>("dischargeId") ?: UUID.randomUUID().toString().also { savedState["dischargeId"] = it }
    private val mutableState = MutableStateFlow(DischargeState(form = DischargeForm(
        type = savedState.get<String>("type")?.let { value -> DischargeType.entries.find { it.name == value } },
        date = savedState["date"] ?: today().format(BirthDateFormat),
        cause = savedState["cause"] ?: "", notes = savedState["notes"] ?: "")))
    val state = mutableState.asStateFlow()
    private var loading = false
    init { load() }

    fun load() {
        if (loading || state.value.saving) return
        loading = true
        mutableState.value = state.value.copy(loading = true, context = null, error = null, confirming = false)
        viewModelScope.launch {
            try {
                val context = withContext(Dispatchers.IO) { repository.loadDischarge(animalId) }
                val previousSession = savedState.get<String>("draftSession")
                val previousRanch = savedState.get<String>("draftRanch")
                if ((previousSession != null && previousSession != context.sessionId) ||
                    (previousRanch != null && previousRanch != context.animal.ranchId)) {
                    mutableState.value = DischargeState(loading = false, error = "La sesión o el rancho cambió. Sal de esta pantalla y abre de nuevo la ficha.", reloadRequired = true)
                } else {
                    savedState["draftSession"] = context.sessionId
                    savedState["draftRanch"] = context.animal.ranchId
                    mutableState.value = state.value.copy(loading = false, context = context, reloadRequired = false)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutableState.value = state.value.copy(loading = false, error =
                (e as? DischargeException)?.explanation ?: "No pudimos consultar esta ficha. Revisa tu conexión e intenta de nuevo.") }
            finally { loading = false }
        }
    }

    fun change(form: DischargeForm) {
        if (state.value.saving || state.value.saved || state.value.context?.canDischarge != true) return
        savedState["type"] = form.type?.name
        savedState["date"] = form.date
        savedState["cause"] = form.cause
        savedState["notes"] = form.notes
        mutableState.value = state.value.copy(form = form, errors = emptyMap(), confirming = false)
    }

    fun requestConfirmation() {
        val current = state.value
        val context = current.context ?: return
        if (!context.canDischarge || current.saving || current.saved || current.reloadRequired) return
        val errors = validateDischarge(current.form, context.animal, today())
        mutableState.value = current.copy(errors = errors, confirming = errors.isEmpty(),
            error = if (errors.isEmpty()) null else "Revisa los campos marcados.")
    }
    fun dismissConfirmation() { if (!state.value.saving) mutableState.value = state.value.copy(confirming = false) }

    fun confirm() {
        val current = state.value
        val context = current.context ?: return
        if (!current.confirming || current.saving || current.saved || current.reloadRequired || !context.canDischarge) return
        mutableState.value = current.copy(saving = true, confirming = false, error = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repository.discharge(context, AnimalDischarge(requestId, current.form)) }
                mutableState.value = state.value.copy(saving = false, saved = true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(saving = false,
                    reloadRequired = (e as? DischargeException)?.reloadRequired ?: true,
                    error = (e as? DischargeException)?.explanation ?: "No pudimos confirmar la baja. Conservamos lo escrito; actualiza la ficha.")
            }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            AnimalDischargeViewModel(app.container.animalDischargeRepository, createSavedStateHandle())
        } }
    }
}
