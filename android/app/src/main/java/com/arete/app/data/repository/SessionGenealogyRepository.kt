package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.GenealogySnapshot

/** Discard an in-flight response if login or the active ranch changed during the read. */
class SessionGenealogyRepository(
    private val delegate: GenealogyRepository,
    private val session: suspend () -> AuthSession?,
    private val now: () -> Long = System::currentTimeMillis
) : GenealogyRepository {
    override suspend fun load(animalId: String): GenealogySnapshot {
        val before = validSession()
        val result = delegate.load(animalId)
        val after = validSession()
        if (before.sessionId != after.sessionId || before.userId != after.userId ||
            before.ranchRevision != after.ranchRevision ||
            before.activeRanch() != result.ranchId || after.activeRanch() != result.ranchId || result.isDemo) {
            throw GenealogyAccessException()
        }
        return result
    }

    // Misma regla que ActiveRanchRepository (HU-14): el rancho elegido o, si no hay, el primero.
    private fun AuthSession.activeRanch(): String? =
        ranches.find { it.ranchId == activeRanchId }?.ranchId ?: ranches.firstOrNull()?.ranchId

    private suspend fun validSession(): AuthSession = session()?.takeIf {
        !it.isDemo && it.userId != null && it.isValid(now())
    } ?: throw GenealogyAccessException()
}
