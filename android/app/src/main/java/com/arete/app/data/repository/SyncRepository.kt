package com.arete.app.data.repository

import com.arete.app.data.local.SessionStore
import com.arete.app.data.local.dao.PendingOperationDao
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SyncRepository(private val pendingOperationDao: PendingOperationDao, sessions: SessionStore) {

    /** Solo cuenta lo capturado por quien tiene la sesión abierta (sin sesión o en demo: 0). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingCount: Flow<Int> = sessions.sessionFlow
        .map { it?.takeUnless { session -> session.isDemo }?.userId }
        .distinctUntilChanged()
        .flatMapLatest { userId -> userId?.let(pendingOperationDao::observePendingCount) ?: flowOf(0) }
}
