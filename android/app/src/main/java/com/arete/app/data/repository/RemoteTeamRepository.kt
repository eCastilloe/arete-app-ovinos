package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.local.SessionStore
import com.arete.app.data.model.*
import com.arete.app.data.remote.*
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import retrofit2.HttpException

class RemoteTeamRepository(
    private val api: TeamApiService,
    private val sessions: SessionStore,
    private val refreshSession: suspend () -> Unit,
    scope: CoroutineScope
) : TeamRepository {
    override val access = sessions.sessionFlow.map(::sessionAccess)
        .stateIn(scope, SharingStarted.Eagerly, null)

    override suspend fun currentAccess(): RanchAccess = sessionAccess(sessions.getSession()) ?: throw RanchAccessDeniedException()
    override suspend fun refreshAccess() { refreshSession(); currentAccess() }

    private fun sessionAccess(session: AuthSession?): RanchAccess? {
        if (session == null || session.isDemo || !session.isValid(System.currentTimeMillis())) return null
        // El mismo rancho que muestra la cabecera (HU-14): el activo o, si ya no está autorizado, el primero.
        val ranch = session.ranches.find { it.ranchId == session.activeRanchId }
            ?: session.ranches.firstOrNull() ?: return null
        // Roles de la BD: rancho = productor, encargado, veterinario; Asociación = admin, tecnico, veterinario.
        // El veterinario usa sus casillas de /auth/yo (por la Asociación llegan todas en true).
        val role = when (ranch.role) {
            "productor" -> RanchRole.PRODUCER
            "encargado", "veterinario" -> RanchRole.WORKER
            "admin", "tecnico" -> RanchRole.ASSOCIATION
            else -> return null
        }
        return RanchAccess(session.userId ?: return null, "", ranch.ranchId, ranch.name, role,
            RanchPermissions(ranch.canCapture, ranch.canEdit, ranch.canExport))
    }

    private suspend fun <T> managedRequest(block: suspend (RanchAccess) -> T): T {
        refreshAccess()
        val session = sessions.getSession()
        val before = sessionAccess(session) ?: throw RanchAccessDeniedException()
        val sessionId = session?.sessionId
        if (!before.allows(RanchAction.MANAGE_TEAM)) throw RanchAccessDeniedException()
        try {
            val result = block(before)
            // Never publish an old ranch's response after logout, another login or a permission change.
            if (sessions.getSession()?.sessionId != sessionId || currentAccess() != before) throw RanchAccessDeniedException()
            return result
        } catch (e: HttpException) {
            if (e.code() in listOf(401, 403, 404)) throw RanchAccessDeniedException()
            val body = runCatching { JsonParser.parseString(e.response()?.errorBody()?.string().orEmpty()).asJsonObject }.getOrNull()
            val fieldErrors = mutableMapOf<TeamField, String>()
            if (e.code() == 409 && body?.get("campo")?.takeIf { it.isJsonPrimitive }?.asString == "email")
                fieldErrors[TeamField.EMAIL] = "Ese correo ya está registrado. Escribe otro correo."
            if (e.code() == 422) body?.get("detail")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { item ->
                val name = runCatching { item.asJsonObject.getAsJsonArray("loc")?.lastOrNull()?.asString }.getOrNull()
                when (name) {
                    "nombre" -> fieldErrors[TeamField.NAME] = "Revisa el nombre: de 2 a 80 caracteres."
                    "email" -> fieldErrors[TeamField.EMAIL] = "Revisa el correo: hasta 120 caracteres."
                    "password" -> fieldErrors[TeamField.PASSWORD] = "Revisa la contraseña: de 8 a 128 caracteres."
                }
            }
            if (fieldErrors.isNotEmpty()) throw TeamValidationException(fieldErrors)
            throw e
        }
    }

    override suspend fun loadTeam() = managedRequest { ranch ->
        TeamSnapshot(ranch.ranchId, ranch.ranchName, api.members(ranch.ranchId).map { it.toMember(ranch.ranchId) }, false)
    }
    override suspend fun create(member: NewTeamMember) = managedRequest { ranch ->
        val errors = validateNewMember(member)
        if (errors.isNotEmpty()) throw TeamValidationException(errors)
        api.create(ranch.ranchId, CreateTeamMemberDto(member)).toMember(ranch.ranchId)
    }
    override suspend fun updatePermissions(id: String, permissions: RanchPermissions) = managedRequest { ranch ->
        val result = api.update(ranch.ranchId, id, TeamPermissionsDto(permissions.capture, permissions.edit, permissions.export))
        if (result.id != id) throw RanchAccessDeniedException()
        result.toMember(ranch.ranchId)
    }
    override suspend fun revoke(id: String) = managedRequest { ranch ->
        val result = api.update(ranch.ranchId, id, TeamPermissionsDto(active = false))
        if (result.id != id) throw RanchAccessDeniedException()
        result.toMember(ranch.ranchId)
    }
}

/** Session changes select the data source; release never supplies a demo repository. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTeamRepository(private val sessions: SessionStore, private val remote: TeamRepository,
    val demo: TeamRepository? = null, scope: CoroutineScope) : TeamRepository {
    override val access = sessions.sessionFlow.map { if (it?.isDemo == true) demo ?: remote else remote }
        .distinctUntilChanged().flatMapLatest { it.access }.stateIn(scope, SharingStarted.Eagerly, null)
    private suspend fun selected() = if (sessions.getSession()?.isDemo == true) demo ?: remote else remote
    override suspend fun currentAccess() = selected().currentAccess()
    override suspend fun refreshAccess() = selected().refreshAccess()
    override suspend fun loadTeam() = selected().loadTeam()
    override suspend fun create(member: NewTeamMember) = selected().create(member)
    override suspend fun updatePermissions(id: String, permissions: RanchPermissions) = selected().updatePermissions(id, permissions)
    override suspend fun revoke(id: String) = selected().revoke(id)
}
