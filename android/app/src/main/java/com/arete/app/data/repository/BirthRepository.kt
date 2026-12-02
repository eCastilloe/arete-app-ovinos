package com.arete.app.data.repository

import com.arete.app.data.model.*
import com.arete.app.data.remote.ApiErrorDto
import com.arete.app.data.remote.BirthApiService
import com.arete.app.data.remote.BirthDto
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.OfflineAnimalEditorRepository.Companion.isNetworkFailure
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Asistente de parto. Las pantallas solo conocen esta interfaz: HU-25 la cumple con un guardado
 * simulado y HU-26 con la API (POST /ranchos/{id}/partos y la subida de la foto).
 */
interface BirthRepository {
    suspend fun loadBirth(motherId: String): BirthContext
    suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt
}

/**
 * [field]: campo del asistente donde va el mensaje (BirthField). [reloadRequired]: la sesión, el
 * rancho o el resultado ya no son confiables; no se debe reintentar sin volver a abrir la ficha.
 */
class BirthException(val explanation: String, val field: String? = null,
                     val reloadRequired: Boolean = false) : Exception(explanation)

/**
 * La madre y los animales del rancho activo para el asistente. Solo pide permiso de LECTURA: un
 * encargado con captura pero sin edición también registra partos (RF-06, CU-05). Que pueda capturar
 * lo dicen `puede_capturar` del rancho y el permiso de captura de su equipo (HU-12); el servidor lo
 * vuelve a exigir al guardar. Sin señal usa la copia del rancho (HU-42).
 */
class RemoteBirthSource(
    private val api: AnimalApiService,
    private val ranches: suspend () -> List<RanchAccessDto>,
    private val teamAllowsCapture: suspend (ranchId: String) -> Boolean,
    private val offline: suspend () -> Pair<RanchAccessDto, RanchSnapshot>? = { null }
) {
    suspend fun load(motherId: String): BirthContext {
        val ranch = ranches().firstOrNull() ?: throw BirthException("No tienes un rancho asignado.")
        val (records, mother) = try {
            val mother = api.animal(motherId).toRecord()
            // La madre se revisa antes de bajar todo el rancho.
            if (mother.id != motherId || mother.ranchId != ranch.ranchId || mother.isExternal) throw notFound()
            readRanch(ranch.ranchId) to mother
        } catch (e: CancellationException) { throw e
        } catch (e: HttpException) {
            if (e.code() == 403 || e.code() == 404) throw notFound()
            throw e
        } catch (e: Exception) {
            if (!isNetworkFailure(e)) throw e
            val snapshot = offline()?.takeIf { it.first.ranchId == ranch.ranchId }?.second ?: throw e
            val records = snapshot.records().map { it.toRecord() }
            records to (records.firstOrNull { it.id == motherId } ?: throw notFound())
        }
        if (mother.id != motherId || mother.ranchId != ranch.ranchId || mother.isExternal) throw notFound()
        val capture = ranch.canCapture && runCatching { teamAllowsCapture(ranch.ranchId) }.getOrDefault(false)
        return BirthContext(ranch.ranchId, ranch.name, capture, mother, records.filter { it.ranchId == ranch.ranchId })
    }

    private suspend fun readRanch(ranchId: String): List<AnimalRecord> {
        val records = mutableListOf<AnimalRecord>()
        var page = 1
        while (true) {
            val result = api.animals(ranchId, page)
            check(result.ranchId == ranchId && result.page == page && result.items.all { it.ranchId == ranchId }) { "Página de otro rancho" }
            records += result.items.map { it.toRecord() }
            check(records.size <= result.total) { "Más animales que el total" }
            if (records.size == result.total) return records
            check(result.items.isNotEmpty()) { "Página vacía antes del total" }
            page++
        }
    }

    private fun notFound() = BirthException("No encontramos este animal en el rancho activo.")
}

/** Contexto del modo demo (sin servidor), armado con los animales de ejemplo del editor. */
fun AnimalEditorContext.toBirthContext(motherId: String): BirthContext {
    val mother = existing?.takeIf { it.id == motherId && it.ranchId == ranchId }
        ?: throw BirthException("No encontramos este animal en el rancho activo.")
    return BirthContext(ranchId, ranchName, canEdit, mother, records.filter { it.ranchId == ranchId }, isDemo)
}

/**
 * Implementación de HU-25: usa la madre y los animales del rancho activo que entrega [source] y
 * simula el guardado: no envía ni guarda nada. Solo se usa en debug (ver BirthRepositoryFactory)
 * para no hacer creer a nadie que su parto quedó registrado antes de HU-26.
 */
class SimulatedBirthRepository(
    private val source: suspend (motherId: String) -> BirthContext,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) }
) : BirthRepository {
    override suspend fun loadBirth(motherId: String): BirthContext = source(motherId).copy(simulatedSave = true)

    override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
        if (!context.canCapture) throw BirthException("No tienes permiso de captura en este rancho.")
        if (validateBirth(form, context, today()).isNotEmpty()) throw BirthException("Revisa los datos marcados antes de guardar.")
        val mother = requireNotNull(context.byId(form.motherId))
        return BirthReceipt(birthId, mother.form.folio, birthTypeLabel(form.lambs.size),
            form.lambs.size, form.liveLambs, simulated = true)
    }
}

/**
 * HU-26 · Guarda el parto en la API (HU-24) en una sola petición y luego sube la foto (HU-05).
 * - Sin señal (o con el servidor despertando), el parto va a la cola del celular (HU-42, CU-05 7a)
 *   con el mismo cuerpo; la foto se sube cuando el parto llegue al servidor.
 * - El id del parto se genera una vez por captura: un reintento no crea un segundo parto.
 * - Los rechazos de la API se muestran junto al campo (OV002–OV006, CA-06.5).
 */
class RemoteBirthRepository(
    /** La madre y el rancho con permiso de lectura y la captura de HU-12 (RemoteBirthSource). */
    private val source: suspend (motherId: String) -> BirthContext,
    private val api: BirthApiService,
    private val queue: suspend (ranchId: String, birthId: String, body: com.google.gson.JsonObject) -> Unit,
    private val uploader: BirthPhotoUploader,
    private val userId: suspend () -> String?,
    private val onSaved: suspend (BirthDto) -> Unit = {},
    /** Pide reintentar la foto más tarde (SyncWorker, con red) cuando no se pudo subir en seguida. */
    private val retryLater: () -> Unit = {},
    private val today: () -> LocalDate = { LocalDate.now(MEXICO) },
    private val now: () -> OffsetDateTime = { OffsetDateTime.now(MEXICO) },
    /** HU-14: confirma que el rancho activo sigue siendo el de la pantalla justo antes de enviar. */
    private val beforeWrite: suspend () -> Unit = {}
) : BirthRepository {
    override suspend fun loadBirth(motherId: String): BirthContext = source(motherId).copy(simulatedSave = false)

    override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
        if (!context.canCapture) throw BirthException("No tienes permiso de captura en este rancho.", reloadRequired = true)
        if (validateBirth(form, context, today()).isNotEmpty()) throw BirthException("Revisa los datos marcados antes de guardar.")
        val user = userId() ?: throw BirthException("Tu sesión terminó. Vuelve a entrar.", reloadRequired = true)
        val photo = requireNotNull(form.photo)
        val body = form.apiBody(birthId, now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
        try { beforeWrite() } catch (e: CancellationException) { throw e
        } catch (e: Exception) { throw BirthException("El rancho activo cambió. Vuelve a abrir la ficha de la madre.", reloadRequired = true) }

        val response = try { api.create(context.ranchId, body) } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (!isNetworkFailure(e)) throw BirthException("No pudimos guardar el parto. Conservamos lo capturado; intenta de nuevo.")
            return enqueue(context, birthId, form, body, user)
        }
        val saved = when {
            response.isSuccessful -> response.body()
            // Servidor dormido o reiniciando (Render): se guarda en el celular como sin señal.
            response.code() in setOf(502, 503, 504) -> return enqueue(context, birthId, form, body, user)
            else -> {
                val raw = response.errorBody()?.string()     // el cuerpo de error solo se puede leer una vez
                alreadySaved(response.code(), raw, birthId) ?: throw rejection(response.code(), raw)
            }
        }
        if (saved == null || saved.id != birthId || saved.ranchId != context.ranchId || saved.motherId != form.motherId)
            throw BirthException("La respuesta del servidor no confirma este parto. Revisa la ficha de la madre antes de capturarlo otra vez.",
                reloadRequired = true)
        runCatching { onSaved(saved) }
        val pending = PendingBirthPhoto(photo.id, birthId, user, photo.path, photo.sha256, photo.sizeBytes)
        val uploaded = saved.photos.orEmpty().any { it.id == photo.id && it.uploadState == "subida" } || uploader.upload(pending)
        if (!uploaded) runCatching { retryLater() }
        return BirthReceipt(saved.id, saved.motherFolio, birthTypeLabel(saved.bornCount), saved.bornCount, saved.liveCount,
            photoPending = !uploaded, lambFolios = saved.lambs.orEmpty().sortedBy { it.order }.mapNotNull { it.folio })
    }

    private suspend fun enqueue(context: BirthContext, birthId: String, form: BirthForm,
                                body: com.google.gson.JsonObject, user: String): BirthReceipt {
        try { queue(context.ranchId, birthId, body) } catch (e: CancellationException) { throw e
        } catch (e: Exception) { throw BirthException("No hay señal y no pudimos guardar el parto en el celular. Intenta de nuevo.") }
        val photo = requireNotNull(form.photo)
        // La foto se registra pendiente; se sube cuando el parto llegue al servidor.
        uploader.remember(PendingBirthPhoto(photo.id, birthId, user, photo.path, photo.sha256, photo.sizeBytes))
        val mother = requireNotNull(context.byId(form.motherId))
        return BirthReceipt(birthId, mother.form.folio, birthTypeLabel(form.lambs.size), form.lambs.size, form.liveLambs,
            queued = true, photoPending = true)
    }

    /** 409 DUPLICADO del mismo id: un intento anterior sí llegó y solo se perdió la respuesta. */
    private suspend fun alreadySaved(code: Int, raw: String?, birthId: String): BirthDto? {
        if (code != 409 || parseError(raw)?.code != "DUPLICADO") return null
        return runCatching { api.birth(birthId).takeIf { it.isSuccessful }?.body() }.getOrNull()
    }

    private fun rejection(code: Int, raw: String?): BirthException {
        val error = parseError(raw)
        return when (code) {
            401 -> BirthException("Tu sesión terminó. Vuelve a entrar; lo capturado se conserva en esta pantalla.", reloadRequired = true)
            403 -> BirthException("Ya no tienes permiso para registrar partos en este rancho.", reloadRequired = true)
            404 -> BirthException("No encontramos este rancho en tu sesión. Vuelve a abrir la ficha de la madre.", reloadRequired = true)
            409, 422 -> when (error?.code) {
                // RN-03 / CA-06.2: la pantalla ofrece "Cómo pedir el alta a la Asociación".
                "OV002" -> BirthException(OUTSIDE_WINDOW, BirthField.DATE)
                "OV003" -> BirthException("El número de crías no coincide con sus datos. Revisa las crías.", BirthField.LAMBS)
                "OV004" -> BirthException("El servidor no recibió la foto. Vuelve a tomarla.", BirthField.PHOTO)
                "OV005" -> BirthException("Los datos de una cría no son coherentes. Revisa sexo y si nació viva.", BirthField.LAMBS)
                // Con la madre ya validada, OV006 es casi siempre el intervalo mínimo entre partos.
                "OV006" -> BirthException("La madre o el semental no son válidos para este parto. Revisa que la madre no tenga " +
                    "otro parto registrado en los últimos meses.", BirthField.MOTHER)
                "DUPLICADO" -> BirthException("Ese parto ya existe. Revisa la ficha de la madre.", reloadRequired = true)
                else -> validation(raw) ?: BirthException(error?.detail?.takeIf { it.isNotBlank() }
                    ?: "El servidor rechazó los datos del parto. Revísalos e intenta de nuevo.")
            }
            else -> BirthException("No pudimos confirmar si el parto se guardó. Revisa la ficha de la madre antes de capturarlo otra vez.",
                reloadRequired = true)
        }
    }

    /** 422 de FastAPI: {"detail": "texto"} de las reglas de la madre o la lista de errores de PartoCrear. */
    private fun validation(raw: String?): BirthException? = runCatching {
        val detail = JsonParser.parseString(raw).asJsonObject.get("detail")
        if (detail.isJsonPrimitive) {
            val text = detail.asString
            val field = when {
                text.contains("semental", ignoreCase = true) -> BirthField.SIRE
                text.contains("madre", ignoreCase = true) -> BirthField.MOTHER
                else -> null
            }
            return@runCatching BirthException(text.trimEnd('.') + ".", field)
        }
        val first = detail.asJsonArray.first().asJsonObject
        val loc = first.getAsJsonArray("loc").map { it.asString }
        val field = when {
            "fecha_parto" in loc -> BirthField.DATE
            "madre_id" in loc -> BirthField.MOTHER
            "semental_id" in loc -> BirthField.SIRE
            "fotos" in loc || first.get("type")?.asString == "foto" -> BirthField.PHOTO
            else -> BirthField.LAMBS
        }
        BirthException(first.get("msg").asString.removePrefix("Value error, ").trimEnd('.') + ".", field)
    }.getOrNull()

    private fun parseError(raw: String?): ApiErrorDto? = runCatching { Gson().fromJson(raw, ApiErrorDto::class.java) }.getOrNull()

    companion object {
        val MEXICO: ZoneId = ZoneId.of("America/Mexico_City")
        const val OUTSIDE_WINDOW = "Fuera de la ventana de registro: solicita el alta a la Asociación."
        const val ENTITY = "parto"
    }
}
