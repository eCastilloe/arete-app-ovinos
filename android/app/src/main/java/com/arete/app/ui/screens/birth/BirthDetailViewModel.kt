package com.arete.app.ui.screens.birth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.model.BirthDetail
import com.arete.app.data.model.BirthDetailPhoto
import com.arete.app.data.repository.BirthDetailException
import com.arete.app.data.repository.BirthDetailRepository
import com.arete.app.ui.navigation.AppRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface BirthPhotoState {
    data object Loading : BirthPhotoState
    data class Shown(val photo: BirthDetailPhoto) : BirthPhotoState
    data object Error : BirthPhotoState
}

data class BirthDetailState(
    val loading: Boolean = true,
    val detail: BirthDetail? = null,
    val error: String? = null,
    val photo: BirthPhotoState = BirthPhotoState.Loading
)

/** HU-27: detalle de solo lectura. La foto se carga aparte: si falla, el parto se sigue viendo. */
class BirthDetailViewModel(
    private val repository: BirthDetailRepository,
    savedState: SavedStateHandle,
    private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val birthId = savedState.get<String>(AppRoutes.ARG_BIRTH_ID).orEmpty()
    private val mutableState = MutableStateFlow(BirthDetailState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var photoJob: Job? = null

    init { reload() }

    fun reload() {
        job?.cancel()
        photoJob?.cancel()
        mutableState.value = BirthDetailState()
        job = viewModelScope.launch {
            try {
                val detail = withContext(io) { repository.loadBirth(birthId) }
                mutableState.value = BirthDetailState(loading = false, detail = detail)
                reloadPhoto()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                mutableState.value = BirthDetailState(loading = false, error = (e as? BirthDetailException)?.explanation
                    ?: "No pudimos consultar el parto. Revisa tu conexión e intenta de nuevo.")
            }
        }
    }

    fun reloadPhoto() {
        val detail = state.value.detail ?: return
        photoJob?.cancel()
        mutableState.update { it.copy(photo = BirthPhotoState.Loading) }
        photoJob = viewModelScope.launch {
            val photo = try { BirthPhotoState.Shown(withContext(io) { repository.loadPhoto(detail) }) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { BirthPhotoState.Error }
            mutableState.update { it.copy(photo = photo) }
        }
    }

    companion object {
        val Factory = viewModelFactory { initializer {
            val app = this[APPLICATION_KEY] as AreteApplication
            BirthDetailViewModel(app.container.birthDetailRepository, createSavedStateHandle())
        } }
    }
}
