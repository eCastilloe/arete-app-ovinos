package com.arete.app.data.repository

import com.arete.app.BuildConfig
import com.arete.app.data.local.AuthSession
import com.arete.app.data.local.SessionStore
import com.arete.app.data.remote.dto.RanchAccessDto
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class RanchContext(val sessionId: String, val revision: Long, val ranch: RanchAccessDto,
    val ranches: List<RanchAccessDto>, val isDemo: Boolean = false) {
    val key get() = "$sessionId:$revision:${ranch.ranchId}"
    // RF-03: encargado no cambia de rancho; un productor con uno no ve el selector.
    val canChoose get() = !isDemo && ranches.any { it.role in SELECTOR_ROLES } && ranches.size > 1
    companion object { val SELECTOR_ROLES = setOf("productor", "admin", "tecnico") }
}

class RanchChangedException : IllegalStateException("El rancho o sus permisos cambiaron. Vuelve a abrir la pantalla.")

class ActiveRanchRepository(
    private val sessions: SessionStore,
    private val refreshProfile: suspend () -> Unit,
    private val now: () -> Long = System::currentTimeMillis
) {
    val context = sessions.sessionFlow.map(::contextOf).distinctUntilChanged()

    private fun contextOf(session: AuthSession?): RanchContext? {
        if (session == null || !session.isValid(now())) return null
        if (session.isDemo) return if (BuildConfig.DEBUG) RanchContext(session.sessionId, 0,
            RanchAccessDto("rancho-de-ejemplo", "Rancho de ejemplo", "productor", "demo", true, true, true, false),
            emptyList(), true) else null
        if (session.userId == null) return null
        val ranch = session.ranches.find { it.ranchId == session.activeRanchId }
            ?: session.ranches.firstOrNull() ?: return null
        return RanchContext(session.sessionId, session.ranchRevision, ranch, session.ranches)
    }

    suspend fun current(): RanchContext? = contextOf(sessions.getSession())
    suspend fun requireCurrent(): RanchContext = current() ?: throw NoAssignedRanchException()

    suspend fun ensureCurrent(expected: RanchContext) {
        val current = current()
        if (current?.key != expected.key || current.ranch != expected.ranch) throw RanchChangedException()
    }

    suspend fun choose(ranchId: String) {
        val before = requireCurrent()
        if (before.ranch.ranchId == ranchId) return
        check(before.canChoose) { "Esta cuenta no puede cambiar de rancho." }
        // Revalidar membresías; el cliente nunca crea permisos ni ranchos.
        refreshProfile()
        while (true) {
            ensureCurrent(before)
            val session = sessions.getSession() ?: throw RanchChangedException()
            val current = contextOf(session) ?: throw RanchChangedException()
            if (current.key != before.key || current.ranch != before.ranch) throw RanchChangedException()
            check(current.canChoose && session.ranches.any { it.ranchId == ranchId }) { "Rancho no autorizado." }
            if (sessions.compareAndSet(session, session.copy(activeRanchId = ranchId,
                    ranchRevision = session.ranchRevision + 1))) return
        }
    }

    /** Una pantalla queda ligada a su visita al rancho, incluso si la red tarda en responder. */
    fun scope() = RanchScope(this, refreshProfile)
}

class RanchScope internal constructor(private val active: ActiveRanchRepository,
    private val refreshProfile: suspend () -> Unit) {
    private var bound: RanchContext? = null
    suspend fun check(): RanchContext {
        val captured = bound ?: active.requireCurrent().also { bound = it }
        active.ensureCurrent(captured)
        return captured
    }
    suspend fun ranches(): List<RanchAccessDto> {
        check()
        refreshProfile()
        return listOf(check().ranch)
    }
}

fun scopedInventory(active: ActiveRanchRepository, create: (RanchScope) -> InventoryRepository) = InventoryRepository {
    val scope = active.scope()
    val ranch = scope.check()
    val result = create(scope).load()
    scope.check()
    check(result.ranchId == ranch.ranch.ranchId)
    result
}

/** La ficha se lee del rancho de su visita; si el rancho cambia mientras responde, se descarta. */
fun scopedDetail(scope: RanchScope, delegate: AnimalDetailRepository) = AnimalDetailRepository { animalId ->
    scope.check()
    delegate.loadDetail(animalId).also { scope.check() }
}

fun scopedEditor(scope: RanchScope, delegate: AnimalEditorRepository) = object : AnimalEditorRepository {
    override suspend fun loadEditor(animalId: String?) = run {
        scope.check()
        delegate.loadEditor(animalId).also { scope.check() }
    }
    override suspend fun save(animalId: String?, form: com.arete.app.data.model.AnimalForm, expectedVersion: Int?) = run {
        scope.check()
        delegate.save(animalId, form, expectedVersion).also { scope.check() }
    }
}
