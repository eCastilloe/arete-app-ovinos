package com.arete.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.arete.app.AreteApplication
import com.arete.app.data.repository.TeamRepository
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
    val teamRepository: TeamRepository,
    lectorArete: LectorArete,
    /** HU-54: QR impreso como respaldo del NFC. */
    lectorRespaldo: LectorArete? = null
) : ViewModel() {

    val access = teamRepository.access
    fun refreshAccess() { viewModelScope.launch {
        try { teamRepository.refreshAccess() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* Keep permissions unavailable on error. */ }
    } }

    val pendingCount: StateFlow<Int> = syncRepository.pendingCount.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0
    )

    private val tagReader = TagReader(lectorArete, viewModelScope, lectorRespaldo)
    val readerState: StateFlow<ReaderState> = tagReader.state
    val hasQrFallback: Boolean get() = tagReader.hasFallback

    fun readTag() {
        tagReader.readTag()
    }

    fun readQr() {
        tagReader.readFallback()
    }

    fun stopReading() = tagReader.cancel()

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
                    teamRepository = app.container.teamRepository,
                    lectorArete = app.container.lectorArete,
                    lectorRespaldo = app.container.lectorRespaldo
                )
            }
        }
    }
}