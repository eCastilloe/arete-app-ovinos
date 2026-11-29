package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.GenealogySnapshot

/** Discard an in-flight response if login or the authorized ranch changed during the read. */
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
            before.ranches.firstOrNull()?.ranchId != result.ranchId ||
            after.ranches.firstOrNull()?.ranchId != result.ranchId || result.isDemo) {
            throw GenealogyAccessException()
        }
        return result
    }

    private suspend fun validSession(): AuthSession = session()?.takeIf {
        !it.isDemo && it.userId != null && it.isValid(now())
    } ?: throw GenealogyAccessException()
}
