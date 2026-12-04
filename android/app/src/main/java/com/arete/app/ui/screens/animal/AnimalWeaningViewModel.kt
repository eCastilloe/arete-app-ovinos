package com.arete.app.ui.screens.animal

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.*
import com.arete.app.data.repository.WeaningContext
import com.arete.app.data.repository.WeaningException
import com.arete.app.data.repository.WeaningRepository
import com.arete.app.data.repository.WeaningResult
import com.arete.app.ui.navigation.AppRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class WeaningState(
    val loading: Boolean = true, val context: WeaningContext? = null, val form: WeaningForm = WeaningForm(),
    val errors: Map<WeaningField, String> = emptyMap(), val error: String? = null,
    val saving: Boolean = false, val result: WeaningResult? = null, val reloadRequired: Boolean = false
)

/** HU-35: pantalla "Confirmar destete". El id se genera una vez por visita, así un reintento no lo duplica. */
class AnimalWeaningViewModel(
    private val repository: WeaningRepository,
    private val savedState: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val animalId = savedState.get<String>(AppRoutes.ARG_ANIMAL_ID).orEmpty()
    private val weaningId = savedState.get<String>(KEY_ID) ?: UUID.randomUUID().toString().also { savedState[KEY_ID] = it }
    private val mutableState = MutableStateFlow(WeaningState(form = restoredForm() ?: WeaningForm()))
    val state = mutableState.asStateFlow()
    private var loading = false

    init { load() }

    private fun restoredForm(): WeaningForm? {
        val date = savedState.get<String>(KEY_DATE) ?: return null
        val destination = savedState.get<String>(KEY_DESTINATION)?.let { code -> WeaningDestination.entries.find { it.code == code } }
        return WeaningForm(destination, savedState[KEY_WEIGHT] ?: "", date)
    }

    private fun remember(form: WeaningForm) {
        savedState[KEY_DESTINATION] = form.destination?.code
        savedState[KEY_WEIGHT] = form.weightKg
        savedState[KEY_DATE] = form.date
    }

    fun load() {
        if (loading || state.value.saving) return
        loading = true
        mutableState.value = state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val context = withContext(io) { repository.load(animalId) }
                val form = restoredForm() ?: WeaningForm(date = today().format(BirthDateFormat)).also(::remember)
                mutableState.value = state.value.copy(loading = false, context = context, form = form, reloadRequired = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(loading = false, context = null,
                    error = (e as? WeaningException)?.explanation ?: "No pudimos abrir el destete. Revisa tu conexión e intenta de nuevo.",
                    reloadRequired = (e as? WeaningException)?.reloadRequired ?: false)
            } finally { loading = false }
        }
    }

    fun change(form: WeaningForm) {
        val current = state.value
        if (current.context == null || current.saving || current.result != null) return
        remember(form)
        mutableState.value = current.copy(form = form, errors = emptyMap(), error = null)
    }

    fun save() {
        val current = state.value
        val context = current.context ?: return
        if (current.saving || current.result != null || current.reloadRequired) return
        val errors = validateWeaning(current.form, context.animal, today())
        if (errors.isNotEmpty()) {
            mutableState.value = current.copy(errors = errors, error = "Revisa los campos marcados.")
            return
        }
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                val result = withContext(io) { repository.save(context, weaningId, current.form) }
                mutableState.value = state.value.copy(saving = false, result = result)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(saving = false,
                    error = (e as? WeaningException)?.explanation ?: "No pudimos guardar el destete. Conservamos lo escrito; intenta de nuevo.",
                    reloadRequired = (e as? WeaningException)?.reloadRequired ?: false)
            }
        }
    }

    companion object {
        private const val KEY_ID = "weaningId"
        private const val KEY_DESTINATION = "destination"
        private const val KEY_WEIGHT = "weight"
        private const val KEY_DATE = "date"

        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            AnimalWeaningViewModel(app.container.weaningRepository, createSavedStateHandle())
        } }
    }
}
