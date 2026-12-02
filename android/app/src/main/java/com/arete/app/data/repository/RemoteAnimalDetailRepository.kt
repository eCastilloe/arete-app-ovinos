package com.arete.app.data.repository

import com.arete.app.data.model.AnimalDetail
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.dto.AnimalDetailDto
import com.arete.app.data.remote.dto.RanchAccessDto
import retrofit2.HttpException

/** Reads one animal in the active authorized ranch, including read-only users. */
class RemoteAnimalDetailRepository(
    private val api: AnimalApiService,
    private val authorizedRanches: suspend () -> List<RanchAccessDto>,
    private val readPhoto: (String, String) -> String? = { _, _ -> null }
) : AnimalDetailRepository {
    override suspend fun loadDetail(animalId: String): AnimalDetail {
        if (animalId.isBlank()) throw AnimalDetailNotFoundException()
        val ranch = authorizedRanches().firstOrNull() ?: throw AnimalDetailNotFoundException()
        val dto = try { api.animal(animalId) } catch (e: HttpException) {
            if (e.code() == 403 || e.code() == 404) throw AnimalDetailNotFoundException()
            throw e
        }
        return dto.toAnimalDetail(animalId, ranch, readPhoto(ranch.ranchId, animalId))
    }
}

/** La misma ficha sale de la API o de la copia guardada (HU-42); solo del rancho autorizado. */
internal fun AnimalDetailDto.toAnimalDetail(animalId: String, ranch: RanchAccessDto, photoPath: String?): AnimalDetail {
    if (id != animalId || ranchId != ranch.ranchId || isExternal) throw AnimalDetailNotFoundException()
    val record = toRecord()
    fun parent(id: String?, folio: String?, external: Boolean, female: Boolean): String = when {
        id == null -> if (female) "Desconocida" else "Desconocido"
        external -> (if (female) "Externa" else "Externo") + folio?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        else -> folio?.takeIf { it.isNotBlank() } ?: "No disponible"
    }
    return AnimalDetail(record.copy(form = record.form.copy(photoPath = photoPath)),
        ranch.name, parent(motherId, motherFolio, motherExternal, true),
        parent(fatherId, fatherFolio, fatherExternal, false), ranch.canEdit, false,
        birthWeightKg = birthWeightKg, circumferenceDate = circumferenceDate,
        entryReasonLabel = if (reason == "nacimiento") "Nacimiento" else record.form.reason?.label.orEmpty(),
        canCapture = ranch.canCapture)
}
