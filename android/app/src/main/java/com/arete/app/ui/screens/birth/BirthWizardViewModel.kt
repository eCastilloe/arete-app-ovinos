package com.arete.app.ui.screens.birth

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.*
import com.arete.app.data.repository.BirthException
import com.arete.app.data.repository.BirthRepository
import com.arete.app.ui.navigation.AppRoutes
import com.google.gson.Gson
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

data class BirthWizardState(
    val loading: Boolean = true,
    val context: BirthContext? = null,
    val form: BirthForm = BirthForm(),
    val step: BirthStep = BirthStep.MOTHER,
    val errors: Map<String, String> = emptyMap(),
    val error: String? = null,
    val photoBusy: Boolean = false,
    val saving: Boolean = false,
    val receipt: BirthReceipt? = null,
    /** La sesión, el rancho o el resultado ya no son confiables: hay que volver a abrir la ficha. */
    val reloadRequired: Boolean = false
) {
    val editable get() = context?.canCapture == true && !saving && receipt == null
    /** CA-06.3: sin foto no se puede guardar ni pasar del paso de la foto. */
    val canSave get() = editable && form.photo != null && !photoBusy && !reloadRequired
}

class BirthWizardViewModel(
    private val repository: BirthRepository,
    private val savedState: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    private val importPhoto: suspend (String) -> BirthPhoto = { throw BirthException("No se pudo preparar la foto.") },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Borra del celular una foto que ya no se va a usar (reemplazada, quitada o sin guardar). */
    private val discardPhoto: (String) -> Unit = {}
) : ViewModel() {
    private val animalId = savedState.get<String>(AppRoutes.ARG_ANIMAL_ID).orEmpty()
    // Un id por captura: HU-26 lo manda a la API para que un reintento no duplique el parto.
    private val birthId = savedState.get<String>(KEY_ID) ?: UUID.randomUUID().toString().also { savedState[KEY_ID] = it }
    /** Ya se intentó un guardado que no es simulado; su resultado puede ser incierto. */
    private var sentToServer = savedState.get<Boolean>(KEY_SENT) ?: false
    private val mutableState = MutableStateFlow(BirthWizardState(
        form = savedState.get<String>(KEY_FORM)?.let { runCatching { Gson().fromJson(it, BirthForm::class.java) }.getOrNull() } ?: BirthForm(),
        step = savedState.get<String>(KEY_STEP)?.let { name -> BirthStep.entries.find { it.name == name } } ?: BirthStep.MOTHER))
    val state = mutableState.asStateFlow()

    init { load() }

    fun load() {
        mutableState.value = state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val context = withContext(io) { repository.loadBirth(animalId) }
                val current = state.value.form
                // La madre de la ficha y la fecha de hoy vienen propuestas (CU-05).
                val form = current.copy(
                    motherId = current.motherId ?: context.mother.id,
                    motherFolio = if (current.motherId == null) context.mother.form.folio else current.motherFolio,
                    date = current.date.ifBlank { today().format(BirthDateFormat) })
                mutableState.value = state.value.copy(loading = false, context = context)
                setForm(form)
                // La cámara pudo regresar mientras se recreaba el proceso y aún se consultaba el rancho.
                savedState.get<String>(KEY_PENDING_PHOTO)?.let { uri ->
                    savedState.remove<String>(KEY_PENDING_PHOTO)
                    attachPhoto(uri)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.value = state.value.copy(loading = false, error = (e as? BirthException)?.explanation
                    ?: "No pudimos consultar el rancho. Revisa tu conexión e intenta de nuevo.")
            }
        }
    }

    fun changeMotherFolio(text: String) = edit { form ->
        form.copy(motherFolio = text, motherId = state.value.context?.byFolio(text)?.id)
    }
    fun changeDate(text: String) = edit { it.copy(date = text) }
    /** Botones "Hoy" y "Ayer" (RNF-04): la fecha sin teclearla. */
    fun pickDaysAgo(days: Int) = changeDate(today().minusDays(days.toLong()).format(BirthDateFormat))
    fun changeSire(id: String?) = edit { it.copy(sireId = id) }
    fun changeMethod(method: ConceptionMethod?) = edit { it.copy(method = method) }

    /** Botones −/+: entre 1 y 5 crías; al bajar se quitan las últimas. */
    fun changeLambCount(count: Int) = edit { form ->
        val wanted = count.coerceIn(1, MAX_LAMBS)
        form.copy(lambs = if (wanted <= form.lambs.size) form.lambs.take(wanted)
            else form.lambs + List(wanted - form.lambs.size) { LambDraft() })
    }
    fun changeLamb(index: Int, lamb: LambDraft) = edit { form ->
        if (index !in form.lambs.indices) form else form.copy(lambs = form.lambs.toMutableList().also { it[index] = lamb })
    }

    fun attachPhoto(uri: String) {
        // En un celular de 2 GB Android puede cerrar la app con la cámara abierta (RNF-01). Al volver,
        // el resultado llega antes de que termine load(): se guarda y se adjunta al terminar.
        if (state.value.context == null) { savedState[KEY_PENDING_PHOTO] = uri; return }
        if (!state.value.editable || state.value.photoBusy) return
        mutableState.value = state.value.copy(photoBusy = true, error = null)
        viewModelScope.launch {
            try {
                val photo = withContext(io) { importPhoto(uri) }
                mutableState.value = state.value.copy(photoBusy = false)
                val previous = state.value.form.photo
                if (!state.value.editable) { discardPhoto(photo.path); return@launch }
                edit { it.copy(photo = photo) }
                previous?.takeIf { it.path != photo.path }?.let { discardPhoto(it.path) }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.value = state.value.copy(photoBusy = false, error = e.message?.takeIf { it.isNotBlank() }
                    ?: "No pudimos preparar la foto. Intenta de nuevo.")
            }
        }
    }
    fun removePhoto() {
        val previous = state.value.form.photo ?: return
        if (!state.value.editable) return
        edit { it.copy(photo = null) }
        discardPhoto(previous.path)
    }
    fun photoError() { mutableState.value = state.value.copy(error = "No pudimos abrir la cámara ni la galería.") }

    /** Avanza solo si el paso actual está completo; los demás pasos se revisan al llegar a ellos. */
    fun next() {
        val current = state.value
        val context = current.context ?: return
        if (!current.editable || current.step == BirthStep.SUMMARY) return
        val stepErrors = validateBirth(current.form, context, today()).filterKeys { it in current.step.fields(current.form) }
        if (stepErrors.isNotEmpty()) {
            mutableState.value = current.copy(errors = stepErrors, error = null)
            return
        }
        goTo(BirthStep.entries[current.step.ordinal + 1], clearErrors = true)
    }

    fun back() {
        val step = state.value.step
        if (state.value.saving || step == BirthStep.MOTHER) return
        goTo(BirthStep.entries[step.ordinal - 1], clearErrors = true)
    }

    /** Desde el resumen se puede regresar a cualquier paso anterior para corregir. */
    fun editStep(step: BirthStep) {
        if (state.value.saving || step.ordinal >= state.value.step.ordinal) return
        goTo(step, clearErrors = true)
    }

    fun save() {
        val current = state.value
        val context = current.context ?: return
        if (!current.canSave) return
        val errors = validateBirth(current.form, context, today())
        if (errors.isNotEmpty()) {
            // Lleva al usuario al primer paso con un error, con el mensaje junto al campo.
            val step = errors.keys.map(::stepOf).minBy { it.ordinal }
            mutableState.value = current.copy(errors = errors, step = step, error = "Revisa los datos marcados.")
            savedState[KEY_STEP] = step.name
            return
        }
        mutableState.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                if (!context.simulatedSave) { sentToServer = true; savedState[KEY_SENT] = true }
                val receipt = withContext(io) { repository.save(context, birthId, current.form) }
                mutableState.value = state.value.copy(saving = false, receipt = receipt)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                val rejected = e as? BirthException
                val field = rejected?.field
                // HU-26: el rechazo del servidor se muestra junto a su campo, en su paso (OV002–OV006).
                mutableState.value = state.value.copy(saving = false,
                    reloadRequired = rejected?.reloadRequired ?: false,
                    errors = if (field != null) mapOf(field to rejected.explanation) else emptyMap(),
                    step = field?.let(::stepOf) ?: state.value.step,
                    error = if (field != null) "El servidor no aceptó el parto. Revisa el dato marcado."
                        else rejected?.explanation ?: "No pudimos guardar el parto. Conservamos lo capturado; intenta de nuevo.")
                savedState[KEY_STEP] = state.value.step.name
            }
        }
    }

    private fun edit(change: (BirthForm) -> BirthForm) {
        if (!state.value.editable) return
        setForm(change(state.value.form))
        mutableState.value = state.value.copy(errors = emptyMap())
    }

    private fun setForm(form: BirthForm) {
        savedState[KEY_FORM] = Gson().toJson(form)
        mutableState.value = state.value.copy(form = form)
    }

    private fun goTo(step: BirthStep, clearErrors: Boolean) {
        savedState[KEY_STEP] = step.name
        mutableState.value = state.value.copy(step = step, errors = if (clearErrors) emptyMap() else state.value.errors, error = null)
    }

    /**
     * Al salir sin guardar (o con el guardado simulado), la foto ya no se usa. Si se intentó guardar
     * en la API y no se sabe si llegó, se conserva: puede hacer falta para subirla (HU-26).
     */
    override fun onCleared() {
        val current = state.value
        val unused = current.receipt?.simulated == true || (current.receipt == null && !sentToServer)
        if (unused) current.form.photo?.let { discardPhoto(it.path) }
    }

    companion object {
        private const val KEY_ID = "birthId"
        private const val KEY_FORM = "birthForm"
        private const val KEY_STEP = "birthStep"
        private const val KEY_PENDING_PHOTO = "birthPendingPhoto"
        private const val KEY_SENT = "birthSent"

        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            BirthWizardViewModel(app.container.birthRepository, createSavedStateHandle(),
                importPhoto = { uri -> app.container.animalPhotoStore.importBirthPhoto(Uri.parse(uri)) },
                discardPhoto = app.container.animalPhotoStore::discardBirthPhoto)
        } }
    }
}
