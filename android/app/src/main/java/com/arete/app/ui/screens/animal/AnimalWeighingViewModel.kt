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
import com.arete.app.data.repository.WeighingContext
import com.arete.app.data.repository.WeighingException
import com.arete.app.data.repository.WeighingRepository
import com.arete.app.data.repository.WeighingResult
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

data class WeighingState(
    val loading: Boolean = true, val context: WeighingContext? = null, val form: WeighingForm = WeighingForm(),
    val suggested: WeighingType? = null, val registered: Set<WeighingType> = emptySet(),
    val errors: Map<WeighingField, String> = emptyMap(), val error: String? = null, val warning: String? = null,
    val saving: Boolean = false, val result: WeighingResult? = null, val reloadRequired: Boolean = false
)

/** HU-34: pantalla "Pesar". El id del pesaje se genera una vez por visita, así un reintento no lo duplica. */
class AnimalWeighingViewModel(
    private val repository: WeighingRepository,
    private val savedState: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val animalId = savedState.get<String>(AppRoutes.ARG_ANIMAL_ID).orEmpty()
    private val weighingId = savedState.get<String>(KEY_ID) ?: UUID.randomUUID().toString().also { savedState[KEY_ID] = it }
    private val mutableState = MutableStateFlow(WeighingState(form = restoredForm() ?: WeighingForm()))
    val state = mutableState.asStateFlow()
    private var loading = false

    init { load() }

    private fun restoredForm(): WeighingForm? {
        val type = savedState.get<String>(KEY_TYPE)?.let { code -> WeighingType.entries.find { it.code == code } } ?: return null
        return WeighingForm(type, savedState[KEY_WEIGHT] ?: "", savedState[KEY_DATE] ?: "", savedState[KEY_CIRCUMFERENCE] ?: "")
    }

    private fun remember(form: WeighingForm) {
        savedState[KEY_TYPE] = form.type.code
        savedState[KEY_WEIGHT] = form.weightKg
        savedState[KEY_DATE] = form.date
        savedState[KEY_CIRCUMFERENCE] = form.circumferenceCm
    }

    fun load() {
        if (loading || state.value.saving) return
        loading = true
        mutableState.value = state.value.copy(loading = true, error = null, warning = null)
        viewModelScope.launch {
            try {
                val context = withContext(io) { repository.load(animalId) }
                val registered = registeredMilestones(context.history)
                val birth = parseBirthDate(context.animal.form.birthDate)
                val restored = restoredForm()
                // Regla A: la sugerencia usa la edad a la fecha del pesaje (hoy, o la ya escrita tras rotar).
                val suggested = suggestWeighingType(ageInDays(birth, restored?.date?.let(::parseBirthDate) ?: today()), registered)
                val form = restored ?: WeighingForm(suggested, date = today().format(BirthDateFormat)).also(::remember)
                mutableState.value = state.value.copy(loading = false, context = context, form = form,
                    suggested = suggested, registered = registered, reloadRequired = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(loading = false, context = null,
                    error = (e as? WeighingException)?.explanation ?: "No pudimos abrir el pesaje. Revisa tu conexión e intenta de nuevo.",
                    reloadRequired = (e as? WeighingException)?.reloadRequired ?: false)
            } finally { loading = false }
        }
    }

    fun change(form: WeighingForm) {
        val current = state.value
        val context = current.context ?: return
        if (current.saving || current.result != null) return
        if (form.type != current.form.type) savedState[KEY_TYPE_CHOSEN] = true
        var next = form
        var suggested = current.suggested
        // Al cambiar la fecha la sugerencia se recalcula; el tipo la sigue mientras no lo elijan a mano.
        if (form.date != current.form.date) parseBirthDate(form.date)?.let { date ->
            suggested = suggestWeighingType(ageInDays(parseBirthDate(context.animal.form.birthDate), date), current.registered)
            if (savedState.get<Boolean>(KEY_TYPE_CHOSEN) != true) next = form.copy(type = suggested)
        }
        remember(next)
        mutableState.value = current.copy(form = next, suggested = suggested, errors = emptyMap(), warning = null, error = null)
    }

    fun save() {
        val current = state.value
        val context = current.context ?: return
        if (current.saving || current.result != null || current.reloadRequired) return
        val errors = validateWeighing(current.form, context.animal, today())
        if (errors.isNotEmpty()) {
            mutableState.value = current.copy(errors = errors, error = "Revisa los campos marcados.")
            return
        }
        // CA-08.2: el aviso se calcula con la edad a la fecha del pesaje, antes de enviar.
        val age = ageInDays(parseBirthDate(context.animal.form.birthDate), requireNotNull(parseBirthDate(current.form.date)))
        val warning = ageWarning(current.form.type, age)
        if (warning != null) {
            mutableState.value = current.copy(warning = warning)
            return
        }
        send(context, current.form)
    }

    fun confirmWarning() {
        val current = state.value
        val context = current.context ?: return
        if (current.warning == null || current.saving) return
        send(context, current.form)
    }

    fun dismissWarning() {
        if (!state.value.saving) mutableState.value = state.value.copy(warning = null)
    }

    private fun send(context: WeighingContext, form: WeighingForm) {
        mutableState.value = state.value.copy(saving = true, warning = null, error = null)
        viewModelScope.launch {
            try {
                val result = withContext(io) { repository.save(context, weighingId, form) }
                mutableState.value = state.value.copy(saving = false, result = result)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                mutableState.value = state.value.copy(saving = false,
                    error = (e as? WeighingException)?.explanation ?: "No pudimos guardar el pesaje. Conservamos lo escrito; intenta de nuevo.",
                    reloadRequired = (e as? WeighingException)?.reloadRequired ?: false)
            }
        }
    }

    companion object {
        private const val KEY_ID = "weighingId"
        private const val KEY_TYPE = "type"
        private const val KEY_TYPE_CHOSEN = "typeChosen"
        private const val KEY_WEIGHT = "weight"
        private const val KEY_DATE = "date"
        private const val KEY_CIRCUMFERENCE = "circumference"

        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            AnimalWeighingViewModel(app.container.weighingRepository, createSavedStateHandle())
        } }
    }
}
