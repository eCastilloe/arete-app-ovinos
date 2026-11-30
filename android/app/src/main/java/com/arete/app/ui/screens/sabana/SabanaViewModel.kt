package com.arete.app.ui.screens.sabana

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.SabanaContext
import com.arete.app.data.model.SabanaReady
import com.arete.app.data.model.SabanaRequest
import com.arete.app.data.repository.SabanaAccessException
import com.arete.app.data.repository.SabanaRepository
import com.arete.app.data.repository.SabanaUnavailableException
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException

data class SabanaUiState(
    val context: SabanaContext? = null,
    val isLoading: Boolean = true,
    val isGenerating: Boolean = false,
    val isOnline: Boolean = false,
    val from: String = "",
    val to: String = "",
    val includeInactive: Boolean = false,
    val error: String? = null,
    val ready: SabanaReady? = null,
    val actionMessage: String? = null,
    val sessionInvalidated: Boolean = false
)

class SabanaViewModel(
    private val repository: SabanaRepository,
    online: Flow<Boolean>,
    sessionContext: Flow<String?>? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val mutableState = MutableStateFlow(SabanaUiState())
    val state = mutableState.asStateFlow()
    private var requestJob: Job? = null
    private var revision = 0
    private var observedSession = false
    private var sessionKey: String? = null

    init {
        viewModelScope.launch {
            online.distinctUntilChanged().collect { connected ->
                mutableState.update { it.copy(isOnline = connected) }
                if (!connected && state.value.isGenerating) {
                    cancelRequest()
                    mutableState.update { it.copy(isGenerating = false, error = OFFLINE_MESSAGE) }
                }
            }
        }
        if (sessionContext != null) viewModelScope.launch {
            sessionContext.distinctUntilChanged().collect { key ->
                val changed = observedSession && key != sessionKey
                observedSession = true
                sessionKey = key
                val disagreesWithLoadedContext = state.value.context?.let { it.sessionKey != key } == true
                if (changed || disagreesWithLoadedContext) invalidateSession()
            }
        }
        load()
    }

    fun load() {
        if (state.value.sessionInvalidated || requestJob?.isActive == true) return
        val currentRevision = ++revision
        mutableState.update { it.copy(isLoading = true, context = null, error = null, ready = null) }
        requestJob = viewModelScope.launch {
            try {
                val context = withContext(ioDispatcher) { repository.getContext() }
                if (currentRevision != revision) return@launch
                if (observedSession && sessionKey != context.sessionKey) {
                    invalidateSession()
                } else {
                    mutableState.update { it.copy(context = context, isLoading = false) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (currentRevision == revision) mutableState.update {
                    it.copy(isLoading = false, error = message(error))
                }
            }
        }
    }

    fun changeFrom(value: String) = change { copy(from = value) }
    fun changeTo(value: String) = change { copy(to = value) }
    fun changeIncludeInactive(value: Boolean) = change { copy(includeInactive = value) }

    private fun change(transform: SabanaUiState.() -> SabanaUiState) {
        if (state.value.sessionInvalidated) return
        cancelRequest()
        mutableState.update {
            it.transform().copy(isGenerating = false, ready = null, error = null, actionMessage = null)
        }
    }

    fun generate() {
        val before = state.value
        if (before.isLoading || before.isGenerating || before.sessionInvalidated) return
        val context = before.context ?: return
        if (!context.canExport) {
            mutableState.update { it.copy(ready = null, error = "No tienes permiso para exportar en este rancho.") }
            return
        }
        if (!before.isOnline) {
            mutableState.update { it.copy(error = OFFLINE_MESSAGE) }
            return
        }
        val request = try {
            SabanaRequest(parseDate(before.from), parseDate(before.to), before.includeInactive)
        } catch (_: Exception) {
            mutableState.update { it.copy(error = "Escribe fechas válidas con formato AAAA-MM-DD.", ready = null) }
            return
        }
        request.validate()?.let { error ->
            mutableState.update { it.copy(error = error, ready = null) }
            return
        }
        val currentRevision = ++revision
        mutableState.update { it.copy(isGenerating = true, ready = null, error = null, actionMessage = null) }
        requestJob = viewModelScope.launch {
            try {
                val ready = withContext(ioDispatcher) { repository.generate(request) }
                if (currentRevision != revision) return@launch
                if (ready.context != context || !ready.context.canExport ||
                    (observedSession && sessionKey != ready.context.sessionKey)) {
                    invalidateSession()
                } else {
                    mutableState.update { it.copy(isGenerating = false, ready = ready) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (currentRevision == revision) mutableState.update {
                    it.copy(isGenerating = false, ready = null, error = message(error))
                }
            }
        }
    }

    fun reportFileAction(message: String) {
        if (!state.value.sessionInvalidated) mutableState.update { it.copy(actionMessage = message) }
    }

    private fun cancelRequest() {
        revision++
        requestJob?.cancel()
    }

    private fun invalidateSession() {
        cancelRequest()
        mutableState.update { SabanaUiState(isLoading = false, isOnline = it.isOnline,
            sessionInvalidated = true, error = "La sesión o el rancho cambió. Vuelve a abrir la Sábana.") }
    }

    private fun parseDate(value: String): LocalDate? {
        if (value.isBlank()) return null
        val date = value.trim()
        require(Regex("\\d{4}-\\d{2}-\\d{2}").matches(date))
        return LocalDate.parse(date).also { require(it.year in 1..9999) }
    }

    private fun message(error: Exception): String = when (error) {
        is SabanaAccessException -> "No tienes acceso para exportar en este rancho. Vuelve a abrir la Sábana."
        is SabanaUnavailableException -> "La generación de la Sábana aún no está disponible. Inténtalo más tarde."
        is IOException -> "No pudimos conectar. Revisa tu internet e inténtalo de nuevo."
        is HttpException -> when (error.code()) {
            401 -> "Tu sesión venció. Vuelve a iniciar sesión."
            403 -> "No tienes permiso para exportar en este rancho."
            else -> "No pudimos generar la Sábana. Inténtalo de nuevo."
        }
        else -> "No pudimos preparar la Sábana. Inténtalo de nuevo."
    }

    companion object {
        const val OFFLINE_MESSAGE = "La Sábana se genera en línea; inténtalo cuando tengas internet"
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as AreteApplication).container
                SabanaViewModel(container.sabanaRepository, container.connectivity.isOnline,
                    container.sabanaSessionContext)
            }
        }
    }
}
