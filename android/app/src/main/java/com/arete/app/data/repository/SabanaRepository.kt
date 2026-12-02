package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.SabanaApiService
import retrofit2.HttpException
import java.net.URLDecoder

interface SabanaRepository {
    suspend fun getContext(): SabanaContext
    suspend fun generate(request: SabanaRequest): SabanaReady
}
class SabanaAccessException : IllegalStateException("Tu sesión o permiso de exportación cambió. Vuelve a abrir la Sábana.")
class SabanaUnavailableException : IllegalStateException("La generación de la Sábana aún no está disponible. Inténtalo más tarde.")

/**
 * Rancho activo de la sesión (HU-14) y su permiso de exportar. La clave cambia si cambia el
 * usuario, el rancho elegido o el permiso, pero no al renovar el token.
 */
fun sabanaContext(session: AuthSession?, allowDemo: Boolean = false, now: Long = System.currentTimeMillis()): SabanaContext? {
    if (session == null || !session.isValid(now)) return null
    if (session.isDemo) return if (allowDemo) SabanaContext("rancho-de-ejemplo", "Rancho de ejemplo", "demo", true, true) else null
    val userId = session.userId?.takeIf { it.isNotBlank() } ?: return null
    // El mismo rancho que muestra la cabecera: el activo o, si ya no está autorizado, el primero.
    val ranch = session.ranches.find { it.ranchId == session.activeRanchId } ?: session.ranches.firstOrNull() ?: return null
    if (ranch.ranchId.isBlank() || ranch.name.isBlank()) return null
    val key = listOf(session.sessionId, userId, session.ranchRevision.toString(), ranch.ranchId, ranch.role,
        ranch.origin, ranch.canExport.toString()).joinToString("|")
    return SabanaContext(ranch.ranchId, ranch.name, key, ranch.canExport)
}

/**
 * HU-49 con el endpoint de HU-48: genera la Sábana en línea. Se revisa el rancho y el permiso
 * antes y después de descargar; si cambiaron mientras respondía, el archivo se descarta.
 */
class RemoteSabanaRepository(
    private val api: SabanaApiService,
    private val context: suspend () -> SabanaContext
) : SabanaRepository {
    override suspend fun getContext() = context()

    override suspend fun generate(request: SabanaRequest): SabanaReady {
        require(request.validate() == null) { request.validate().orEmpty() }
        val before = getContext()
        if (!before.canExport) throw SabanaAccessException()
        val response = api.export(before.ranchId, request.from?.toString(), request.to?.toString(), request.includeInactive)
        if (response.code() in setOf(401, 403, 404)) throw SabanaAccessException()
        if (!response.isSuccessful) throw HttpException(response)
        val bytes = response.body()?.use { it.bytes() } ?: throw IllegalStateException("La respuesta llegó vacía.")
        val after = getContext()
        if (after.sessionKey != before.sessionKey || after.ranchId != before.ranchId || !after.canExport) throw SabanaAccessException()
        val fileName = fileNameFrom(response.headers()["Content-Disposition"]) ?: "Sabana_${before.ranchName}.xlsx"
        return SabanaReady(before, SabanaDocument(fileName, bytes))
    }

    companion object {
        /** Prefiere filename* (UTF-8, conserva acentos) y, si no viene, filename. */
        fun fileNameFrom(header: String?): String? {
            if (header.isNullOrBlank()) return null
            Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)?.let {
                return runCatching { URLDecoder.decode(it.trim(), "UTF-8") }.getOrNull()
            }
            return Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)?.trim()
        }
    }
}
