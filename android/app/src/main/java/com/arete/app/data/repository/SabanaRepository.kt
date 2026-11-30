package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*

interface SabanaRepository {
    suspend fun getContext(): SabanaContext
    suspend fun generate(request: SabanaRequest): SabanaReady
}
class SabanaAccessException : IllegalStateException("Tu sesión o permiso de exportación cambió. Vuelve a abrir la Sábana.")
class SabanaUnavailableException : IllegalStateException("La generación de la Sábana aún no está disponible. Inténtalo más tarde.")

// Identidad estable durante renovaciones de token; incluye el rancho y su permiso.
// HU-14 sustituirá firstOrNull por el rancho activo autorizado al integrar su PR.
fun sabanaContext(session: AuthSession?, allowDemo: Boolean = false, now: Long = System.currentTimeMillis()): SabanaContext? {
    if (session == null || !session.isValid(now)) return null
    if (session.isDemo) return if (allowDemo) SabanaContext("rancho-de-ejemplo", "Rancho de ejemplo", "demo", true, true) else null
    val userId = session.userId?.takeIf { it.isNotBlank() } ?: return null
    val ranch = session.ranches.firstOrNull() ?: return null
    if (ranch.ranchId.isBlank() || ranch.name.isBlank()) return null
    val key = listOf(session.sessionId, userId, ranch.ranchId, ranch.role, ranch.origin, ranch.canExport.toString()).joinToString("|")
    return SabanaContext(ranch.ranchId, ranch.name, key, ranch.canExport)
}

// HU-48 aún no publica método/ruta/parámetros/respuesta. No se inventa una llamada HTTP.
class PendingSabanaRepository(private val context: suspend () -> SabanaContext) : SabanaRepository {
    override suspend fun getContext() = context()
    override suspend fun generate(request: SabanaRequest): SabanaReady {
        require(request.validate() == null) { request.validate().orEmpty() }
        if (!getContext().canExport) throw SabanaAccessException()
        throw SabanaUnavailableException()
    }
}
