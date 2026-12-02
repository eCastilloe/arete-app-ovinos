package com.arete.app.data.repository

import com.arete.app.data.model.*
import com.arete.app.data.remote.SabanaApiService
import retrofit2.HttpException
import java.io.ByteArrayOutputStream
import java.net.URLDecoder

interface SabanaRepository {
    suspend fun getContext(): SabanaContext
    suspend fun generate(request: SabanaRequest): SabanaReady
}
class SabanaAccessException : IllegalStateException("Tu sesión o permiso de exportación cambió. Vuelve a abrir la Sábana.")

/** Roles que exportan siempre, igual que el servidor (RanchAccess.allows y validar_rancho). */
private val ALWAYS_EXPORT = setOf("productor", "admin", "tecnico")

/**
 * Contexto de la Sábana a partir del rancho activo (HU-14). La llave cambia si cambia la sesión,
 * el rancho elegido o sus permisos, así que un archivo de otro rancho nunca se guarda ni se comparte.
 */
fun sabanaContext(active: RanchContext?): SabanaContext? {
    val ranch = active?.ranch ?: return null
    if (ranch.ranchId.isBlank() || ranch.name.isBlank()) return null
    val canExport = ranch.canExport || ranch.role in ALWAYS_EXPORT
    val key = listOf(active.key, ranch.role, ranch.origin, canExport.toString()).joinToString("|")
    return SabanaContext(ranch.ranchId, ranch.name, key, canExport, active.isDemo)
}

/** HU-48: GET /ranchos/{id}/sabana con el rancho activo; el servidor vuelve a validar permiso y rancho. */
class RemoteSabanaRepository(
    private val api: SabanaApiService,
    private val current: suspend () -> SabanaContext?
) : SabanaRepository {
    override suspend fun getContext(): SabanaContext = current() ?: throw SabanaAccessException()

    override suspend fun generate(request: SabanaRequest): SabanaReady {
        request.validate()?.let { throw IllegalArgumentException(it) }
        val context = getContext()
        if (!context.canExport) throw SabanaAccessException()
        val response = api.export(context.ranchId, request.from?.toString(), request.to?.toString(), request.includeInactive)
        if (!response.isSuccessful) throw HttpException(response)
        val bytes = response.body()?.use { body ->
            require(body.contentType()?.toString()?.substringBefore(';')?.trim()
                ?.equals(SabanaDocument.MIME, ignoreCase = true) == true) {
                "No se recibió un archivo Excel válido."
            }
            val length = body.contentLength()
            require(length <= SabanaDocument.MAX_BYTES) { "El archivo es demasiado grande." }
            // El servidor puede enviar sin Content-Length. Limitar también los bytes leídos
            // evita cargar una respuesta ilimitada antes de mostrar Guardar o Compartir.
            val bytes = body.byteStream().use { input ->
                ByteArrayOutputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        require(output.size() + read <= SabanaDocument.MAX_BYTES) {
                            "El archivo es demasiado grande."
                        }
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray()
                }
            }
            require(length < 0 || bytes.size.toLong() == length) { "El archivo no se descargó completo." }
            bytes
        } ?: throw IllegalStateException("Respuesta vacía")
        // Si cambió el rancho activo mientras se descargaba, el archivo no se entrega.
        if (getContext() != context) throw SabanaAccessException()
        val document = SabanaDocument(fileName(response.headers()["Content-Disposition"]), bytes)
        document.validate()
        return SabanaReady(context, document)
    }

    companion object {
        /** Toma filename* (RFC 5987) o filename; si no es un nombre .xlsx seguro, usa Sabana.xlsx. */
        fun fileName(disposition: String?): String {
            val encoded = disposition?.let { Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(it) }
                ?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            val plain = disposition?.let { Regex("filename=\"([^\"]+)\"").find(it) }?.groupValues?.get(1)
            return listOfNotNull(encoded, plain).firstOrNull { SabanaDocument.isSafeFileName(it) } ?: "Sabana.xlsx"
        }
    }
}
