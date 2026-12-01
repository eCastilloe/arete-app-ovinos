package com.arete.app.ui.screens.genealogy

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.GenealogySnapshot
import com.arete.app.data.repository.GenealogyAccessException
import com.arete.app.data.repository.GenealogyIncompleteException
import com.arete.app.data.repository.GenealogyRepository
import com.arete.app.data.repository.NoAssignedRanchException
import com.arete.app.ui.navigation.AppRoutes
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException

data class GenealogyUiState(
    val isLoading: Boolean = true,
    val snapshot: GenealogySnapshot? = null,
    val error: String? = null,
    val canRetry: Boolean = true
)

/** One instance per navigation entry: retries never keep an old family's data. */
class GenealogyViewModel(
    private val repository: GenealogyRepository,
    private val savedState: SavedStateHandle,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    sessionContext: Flow<String?>? = null
) : ViewModel() {
    private val mutableState = MutableStateFlow(GenealogyUiState())
    val state: StateFlow<GenealogyUiState> = mutableState.asStateFlow()
    private var loading: Job? = null
    private var sessionInvalidated = false

    init {
        if (sessionContext != null) viewModelScope.launch {
            sessionContext.distinctUntilChanged().drop(1).collect {
                sessionInvalidated = true
                loading?.cancel()
                mutableState.value = GenealogyUiState(false,
                    error = "La sesión cambió. Vuelve a abrir la ficha.", canRetry = false)
            }
        }
        retry()
    }

    fun retry() {
        if (sessionInvalidated || loading?.isActive == true) return
        val animalId = savedState.get<String>(AppRoutes.ARG_ANIMAL_ID).orEmpty()
        mutableState.value = GenealogyUiState()
        if (animalId.isBlank()) {
            mutableState.value = GenealogyUiState(false, error = "No encontramos el animal. Vuelve a su ficha.")
            return
        }
        loading = viewModelScope.launch {
            mutableState.value = try {
                val snapshot = withContext(ioDispatcher) { repository.load(animalId) }
                if (snapshot.animal.id != animalId) throw GenealogyAccessException()
                GenealogyUiState(isLoading = false, snapshot = snapshot)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: NoAssignedRanchException) {
                GenealogyUiState(false, error = "No tienes ranchos asignados.")
            } catch (exception: GenealogyAccessException) {
                GenealogyUiState(false, error = "No tienes acceso a la familia de este animal.")
            } catch (exception: GenealogyIncompleteException) {
                GenealogyUiState(false, error = "No pudimos cargar la familia completa. Intenta de nuevo.")
            } catch (exception: HttpException) {
                GenealogyUiState(false, error = when (exception.code()) {
                    401 -> "Tu sesión venció. Vuelve a entrar."
                    403, 404 -> "No tienes acceso a la familia de este animal."
                    else -> "El servicio no está disponible. Intenta de nuevo más tarde."
                })
            } catch (exception: IOException) {
                GenealogyUiState(false, error = "No pudimos consultar la familia. Revisa tu conexión e intenta de nuevo.")
            } catch (exception: Exception) {
                GenealogyUiState(false, error = "No pudimos cargar la familia completa. Intenta de nuevo.")
            }
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as AreteApplication
                GenealogyViewModel(app.container.genealogyRepository, createSavedStateHandle(),
                    sessionContext = app.container.tokenStorage.sessionFlow.map(::genealogySessionContext))
            }
        }
    }
}

/** Token rotation keeps the same access context; changing user/ranch/role does not. */
internal fun genealogySessionContext(session: AuthSession?): String? = session?.let {
    val ranch = it.ranches.firstOrNull()
    listOf(it.sessionId, it.userId, it.isDemo, ranch?.ranchId, ranch?.role, ranch?.origin).joinToString("|")
}
