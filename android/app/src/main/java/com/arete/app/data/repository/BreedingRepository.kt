package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.BreedingApiService
import com.arete.app.data.remote.BreedingEventDto
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.OfflineAnimalEditorRepository.Companion.isNetworkFailure
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import retrofit2.Response
import java.time.LocalDate
import java.time.ZoneId

/** Lo que las pantallas de empadre y diagnóstico necesitan del rancho activo. */
data class BreedingContext(
    val ranchId: String, val ranchName: String, val sessionId: String,
    val females: List<AnimalRecord>, val sires: List<AnimalRecord>
)

class BreedingException(val explanation: String, val reloadRequired: Boolean = false) : Exception(explanation)

interface BreedingRepository {
    suspend fun load(): BreedingContext
    suspend fun save(context: BreedingContext, form: BreedingForm): List<BreedingEvent>
    /** Empadres en curso: los que todavía admiten diagnóstico. */
    suspend fun openEvents(context: BreedingContext): List<BreedingEvent>
    suspend fun diagnose(context: BreedingContext, eventId: String, diagnosis: Diagnosis): BreedingEvent
}

/** Todos los animales del rancho, página por página, comprobando que sean de ese rancho. */
suspend fun readRanchRecords(api: AnimalApiService, ranchId: String): List<AnimalRecord> {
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

fun BreedingEventDto.toEvent() = BreedingEvent(
    id, femaleId, folio, method, LocalDate.parse(startDate), endDate?.let(LocalDate::parse), status, result,
    LocalDate.parse(windowStart), LocalDate.parse(windowEnd)
)

/** Cuerpo de POST /ranchos/{id}/empadres. */
fun breedingBody(form: BreedingForm): JsonObject = JsonObject().apply {
    add("hembra_ids", JsonArray().also { ids -> form.selected.sorted().forEach(ids::add) })
    addProperty("metodo", form.method.code)
    form.sireId?.let { addProperty("semental_id", it) }
    form.externalSire.trim().takeIf { it.isNotEmpty() }?.let { addProperty("semental_externo", it) }
    addProperty("fecha_inicio", requireNotNull(parseBirthDate(form.startDate)).toString())
    if (form.method == BreedingMethod.NATURAL) parseBirthDate(form.endDate)?.let { addProperty("fecha_fin", it.toString()) }
}

/**
 * HU-38: empadre de una o varias hembras y diagnóstico de preñez contra la API (HU-37).
 * Necesita señal: a diferencia del parto, el empadre no se guarda en la cola del celular porque la
 * API no acepta un id propio, y un reintento tras un corte podría duplicarlo (la API lo frena con 409).
 */
class RemoteBreedingRepository(
    private val readAnimals: suspend (ranchId: String) -> List<AnimalRecord>,
    private val api: BreedingApiService,
    private val ranches: suspend () -> List<RanchAccessDto>,
    private val teamAllowsCapture: suspend (ranchId: String) -> Boolean,
    private val session: suspend () -> AuthSession?,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    /** HU-14: confirma que el rancho activo sigue siendo el de la pantalla justo antes de enviar. */
    private val beforeWrite: suspend () -> Unit = {},
    /** CA-21.4 y CA-38: al marcar vacía se quitan los avisos de parto de ese empadre (HU-39). */
    private val onEmpty: suspend (eventId: String) -> Unit = {}
) : BreedingRepository {
    /** Rancho de la última carga: solo ese contexto puede escribir (la carga liga el rancho activo). */
    @Volatile private var loadedRanchId: String? = null
    /** Hembra de cada empadre abierto que se listó: el diagnóstico debe responder por esa misma hembra. */
    private val listedFemales = java.util.concurrent.ConcurrentHashMap<String, String>()

    private suspend fun sessionId(): String {
        val current = session() ?: throw BreedingException("Tu sesión terminó. Vuelve a entrar.", true)
        if (current.isDemo) throw BreedingException("El empadre no está disponible en modo de prueba.", true)
        return current.sessionId
    }

    override suspend fun load(): BreedingContext {
        val identity = sessionId()
        val ranch = try { ranches() } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                throw BreedingException(if (isNetworkFailure(e)) NO_SIGNAL else "No pudimos consultar tu rancho. Intenta de nuevo.")
            }.firstOrNull() ?: throw BreedingException("No tienes un rancho asignado.", true)
        val capture = ranch.canCapture && try { teamAllowsCapture(ranch.ranchId) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                throw BreedingException(if (isNetworkFailure(e)) NO_SIGNAL else "No pudimos consultar tus permisos. Intenta de nuevo.")
            }
        if (!capture) throw BreedingException("No tienes permiso de captura en este rancho.", true)
        val records = try { readAnimals(ranch.ranchId) } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (isNetworkFailure(e)) throw BreedingException(NO_SIGNAL)
            throw BreedingException("No pudimos leer los animales del rancho. Intenta de nuevo.")
        }
        val own = records.filter { it.ranchId == ranch.ranchId }
        loadedRanchId = ranch.ranchId
        return BreedingContext(ranch.ranchId, ranch.name, identity, eligibleFemales(own), eligibleSires(own))
            .also { checkContext(it) }
    }

    private suspend fun checkContext(context: BreedingContext) {
        if (sessionId() != context.sessionId) throw BreedingException("Tu sesión cambió. Vuelve a abrir la pantalla.", true)
        if (loadedRanchId != context.ranchId) throw BreedingException("El rancho cambió. Vuelve a abrir la pantalla.", true)
        try { beforeWrite() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw BreedingException("El rancho cambió. Vuelve a abrir la pantalla.", true) }
    }

    override suspend fun save(context: BreedingContext, form: BreedingForm): List<BreedingEvent> {
        if (validateBreeding(form, context.sires, today()).isNotEmpty()) throw BreedingException("Revisa los datos marcados.")
        if (form.selected.any { id -> context.females.none { it.id == id } })
            throw BreedingException("Una de las hembras ya no está disponible. Vuelve a abrir la pantalla.", true)
        checkContext(context)
        val response = call(mutating = true) { api.create(context.ranchId, breedingBody(form)) }
        checkContext(context)
        val records = response.body()?.takeIf { response.code() == 201 }
            ?: throw failure(response, "No pudimos confirmar el empadre. Revisa los empadres antes de repetirlo.")
        if (records.size != form.selected.size || records.map { it.id }.toSet().size != records.size ||
            records.any { it.ranchId != context.ranchId || it.result != "en_curso" } ||
            records.map { it.femaleId }.toSet() != form.selected)
            throw BreedingException("La respuesta no confirma todas las hembras. Revisa los empadres antes de repetirlo.", true)
        return confirmedEvents(records)
    }

    override suspend fun openEvents(context: BreedingContext): List<BreedingEvent> {
        checkContext(context)
        val events = mutableListOf<BreedingEvent>()
        var page = 1
        while (true) {
            val response = call { api.list(context.ranchId, page) }
            checkContext(context)
            val items = response.body()?.takeIf { response.isSuccessful }
                ?: throw failure(response, "No pudimos leer los empadres. Intenta de nuevo.")
            if (items.any { it.ranchId != context.ranchId } ||
                items.map { it.id }.toSet().size != items.size || items.any { item -> events.any { it.id == item.id } })
                throw BreedingException("La lista de empadres cambió. Actualiza para consultarla de nuevo.", true)
            events += items.map { it.toEvent() }
            if (items.size < BreedingApiService.PAGE_SIZE) break
            page++
        }
        val open = events.filter { it.result == "en_curso" }
        listedFemales.clear()
        open.forEach { listedFemales[it.id] = it.femaleId }
        return open.sortedWith(compareBy({ it.windowStart }, { it.folio }))
    }

    override suspend fun diagnose(context: BreedingContext, eventId: String, diagnosis: Diagnosis): BreedingEvent {
        checkContext(context)
        val body = JsonObject().apply { addProperty("prenez_estado", diagnosis.code) }
        val response = call(mutating = true) { api.diagnose(eventId, body) }
        checkContext(context)
        val record = response.body()?.takeIf { response.isSuccessful }
            ?: throw failure(response, "No pudimos confirmar el diagnóstico. Actualiza la lista antes de repetirlo.")
        // La hembra debe ser la del empadre listado, aunque ya no sea elegible para empadre (pudo
        // cambiar de categoría). Si el empadre no se listó, debe ser una hembra elegible del rancho.
        val expectedFemale = listedFemales[eventId]
        val sameFemale = if (expectedFemale != null) record.femaleId == expectedFemale
            else context.females.any { it.id == record.femaleId }
        if (record.id != eventId || record.ranchId != context.ranchId || !sameFemale ||
            record.status != diagnosis.code ||
            record.result != (if (diagnosis == Diagnosis.EMPTY) "sin_parto" else "en_curso"))
            throw BreedingException("La respuesta no confirma este diagnóstico. Actualiza la lista.", true)
        val event = confirmedEvents(listOf(record)).single()
        if (diagnosis == Diagnosis.EMPTY) try { onEmpty(eventId) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                throw BreedingException("El diagnóstico quedó guardado, pero no pudimos quitar los avisos del celular. Actualiza la lista y revisa los avisos.", true)
            }
        return event
    }

    private fun confirmedEvents(records: List<BreedingEventDto>): List<BreedingEvent> = try {
        records.map { record -> record.toEvent().also {
            require(!it.id.isNullOrBlank() && !it.windowEnd.isBefore(it.windowStart))
        } }
    } catch (e: Exception) {
        throw BreedingException(UNCONFIRMED, true)
    }

    private suspend fun <T> call(mutating: Boolean = false, block: suspend () -> Response<T>): Response<T> =
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            throw BreedingException(if (mutating) {
                if (isNetworkFailure(e)) "Sin señal: no pudimos confirmar el resultado. Revisa Diagnóstico de preñez antes de repetirlo."
                else UNCONFIRMED
            } else if (isNetworkFailure(e)) NO_SIGNAL else UNCONFIRMED, reloadRequired = mutating)
        }

    /** Convierte el rechazo de la API en un mensaje del productor; muestra el motivo que da el servidor. */
    private fun failure(response: Response<*>, fallback: String): BreedingException = when (response.code()) {
        401 -> BreedingException("Tu sesión terminó. Vuelve a entrar.", true)
        403 -> BreedingException("Ya no tienes permiso de captura en este rancho.", true)
        404 -> BreedingException("El empadre o el animal ya no está disponible. Actualiza la lista.", true)
        409, 422 -> BreedingException(serverReason(response) ?: "El servidor rechazó los datos. Revisa lo escrito.")
        else -> BreedingException(fallback)
    }

    private fun serverReason(response: Response<*>): String? = runCatching {
        val json = JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject
        listOf("detalle", "detail").firstNotNullOfOrNull { key ->
            json.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    companion object {
        private const val NO_SIGNAL = "Sin señal: el empadre se registra con internet. Intenta de nuevo cuando tengas señal."
        private const val UNCONFIRMED = "No pudimos confirmar el resultado. Actualiza la lista antes de volver a intentarlo."
    }
}
