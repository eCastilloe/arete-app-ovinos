package com.arete.app.data.repository

import com.arete.app.data.model.*
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.OfflineAnimalEditorRepository.Companion.isNetworkFailure
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.time.LocalDate
import java.time.ZoneId

/**
 * HU-25 · Asistente de parto. Las pantallas solo conocen esta interfaz: HU-26 la cumplirá con la API
 * (POST /ranchos/{id}/partos y la subida de la foto) sin tocar el asistente.
 */
interface BirthRepository {
    suspend fun loadBirth(motherId: String): BirthContext
    suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt
}

class BirthException(val explanation: String) : Exception(explanation)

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
