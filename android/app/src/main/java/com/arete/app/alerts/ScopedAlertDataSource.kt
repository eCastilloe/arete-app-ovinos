package com.arete.app.alerts

import com.arete.app.data.repository.ActiveRanchRepository

/** La futura fuente HU-37 debe consultar el rancho activo y devolver su mismo ID. */
class ScopedAlertDataSource(private val active: ActiveRanchRepository,
    private val delegate: AlertDataSource) : AlertDataSource {
    override suspend fun load(): AlertInput? {
        val before = active.current() ?: return null
        val input = delegate.load()
        val after = active.current()
        return input?.takeIf { after?.key == before.key && after.ranch == before.ranch && it.ranchId == before.ranch.ranchId }
    }
}
