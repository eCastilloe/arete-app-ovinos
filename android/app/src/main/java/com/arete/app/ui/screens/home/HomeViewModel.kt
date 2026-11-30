package com.arete.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.data.local.SessionStore
import com.arete.app.data.repository.sabanaContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import com.arete.app.data.repository.AuthRepository
import com.arete.app.data.repository.SyncRepository
import com.arete.app.reader.LectorArete
import com.arete.app.reader.ReaderState
import com.arete.app.reader.TagReader
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(
    private val authRepository: AuthRepository,
    syncRepository: SyncRepository,
    lectorArete: LectorArete,
    sessionStore: SessionStore? = null
) : ViewModel() {

    val canExport = (sessionStore?.sessionFlow?.map {
        sabanaContext(it, allowDemo = BuildConfig.DEBUG)?.canExport == true
    } ?: flowOf(false)).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val pendingCount: StateFlow<Int> = syncRepository.pendingCount.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0
    )

    private val tagReader = TagReader(lectorArete, viewModelScope)
    val readerState: StateFlow<ReaderState> = tagReader.state

    fun readTag() {
        tagReader.readTag()
    }

    fun onAnimalOpened() {
        tagReader.onAnimalOpened()
    }

    fun logout() {
        viewModelScope.launch {
            authRepository.logout()
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as AreteApplication
                HomeViewModel(
                    authRepository = app.container.authRepository,
                    syncRepository = app.container.syncRepository,
                    lectorArete = app.container.lectorArete,
                    sessionStore = app.container.tokenStorage
                )
            }
        }
    }
}
