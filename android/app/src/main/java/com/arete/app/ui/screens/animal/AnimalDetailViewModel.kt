package com.arete.app.ui.screens.animal

import androidx.lifecycle.*
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.AnimalDetail
import com.arete.app.data.model.WeightHistory
import com.arete.app.data.repository.*
import com.arete.app.ui.navigation.AppRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** HU-36: estado de la sección de pesos, independiente del resto de la ficha. */
sealed interface AnimalWeightsState {
    data object Hidden : AnimalWeightsState
    data object Loading : AnimalWeightsState
    data object Unavailable : AnimalWeightsState
    data object Error : AnimalWeightsState
    data class Loaded(val history: WeightHistory) : AnimalWeightsState
}

data class AnimalDetailState(
    val loading: Boolean = true, val detail: AnimalDetail? = null, val error: String? = null,
    val onDate: LocalDate = LocalDate.now(ZoneId.of("America/Mexico_City")),
    val weights: AnimalWeightsState = AnimalWeightsState.Hidden
)

class AnimalDetailViewModel(
    private val repository: AnimalDetailRepository,
    savedState: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    private val weightsRepository: AnimalWeightsRepository = AnimalWeightsRepository { null }
) : ViewModel() {
    private val animalId = savedState.get<String>(AppRoutes.ARG_ANIMAL_ID).orEmpty()
    private val mutableState = MutableStateFlow(AnimalDetailState(onDate = today()))
    val state = mutableState.asStateFlow()
    private var loadingJob: Job? = null
    private var weightsJob: Job? = null

    init { reload() }

    fun reload() {
        loadingJob?.cancel()
        weightsJob?.cancel()
        // Clear old ranch data while rechecking access, including after returning from editing.
        mutableState.value = AnimalDetailState(onDate = today())
        loadingJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) { repository.loadDetail(animalId) }
                mutableState.value = AnimalDetailState(loading = false, detail = detail, onDate = today())
                reloadWeights()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.value = AnimalDetailState(loading = false, onDate = today(), error =
                    if (e is AnimalDetailNotFoundException) "Esta ficha no está disponible en tu rancho."
                    else "No pudimos cargar la ficha de tu rancho. Intenta de nuevo.")
            }
        }
    }

    /** Solo vuelve a pedir los pesos; la ficha ya cargada se conserva. */
    fun reloadWeights() {
        if (mutableState.value.detail == null) return
        weightsJob?.cancel()
        mutableState.update { it.copy(weights = AnimalWeightsState.Loading) }
        weightsJob = viewModelScope.launch {
            val weights = try {
                withContext(Dispatchers.IO) { weightsRepository.loadWeights(animalId) }
                    ?.let { AnimalWeightsState.Loaded(it) } ?: AnimalWeightsState.Unavailable
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { AnimalWeightsState.Error }
            mutableState.update { it.copy(weights = weights) }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            AnimalDetailViewModel(app.container.animalDetailRepository, createSavedStateHandle(),
                weightsRepository = app.container.animalWeightsRepository)
        } }
    }
}
