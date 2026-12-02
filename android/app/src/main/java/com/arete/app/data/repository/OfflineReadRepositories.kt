package com.arete.app.data.repository

import com.arete.app.data.model.AnimalDetail
import com.arete.app.data.model.AnimalEditorContext
import com.arete.app.data.model.InventorySnapshot
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.OfflineAnimalEditorRepository.Companion.isNetworkFailure

/*
 * HU-42, lectura sin señal: cada pantalla intenta la API como siempre y, solo si falla por falta de
 * red, usa la copia guardada del rancho activo de la sesión. Sin copia, se muestra el error de siempre.
 */

/** Rancho activo y copia guardada del usuario de la sesión; null si no hay copia. */
class OfflineRanchSource(
    private val activeRanch: suspend () -> RanchAccessDto,
    private val userId: suspend () -> String?,
    private val snapshots: RanchSnapshotRepository
) {
    suspend fun load(): Pair<RanchAccessDto, RanchSnapshot>? {
        val ranch = activeRanch()
        val snapshot = userId()?.let { snapshots.load(it, ranch.ranchId) } ?: return null
        return ranch to snapshot
    }
}

class OfflineInventoryRepository(
    private val online: InventoryRepository,
    private val source: OfflineRanchSource
) : InventoryRepository {
    override suspend fun load(): InventorySnapshot = try {
        online.load()
    } catch (e: Exception) {
        if (!isNetworkFailure(e)) throw e
        val (ranch, snapshot) = source.load() ?: throw e
        InventorySnapshot(ranch.ranchId, snapshot.ranchName,
            snapshot.inventory().filterNot { it.isExternal }.map { it.toInventoryAnimal() },
            canEdit = ranch.canEdit && snapshot.canEdit, savedOfflineAt = snapshot.savedAt,
            pendingSyncIds = snapshot.pendingIds)
    }
}

class OfflineAnimalDetailRepository(
    private val online: AnimalDetailRepository,
    private val source: OfflineRanchSource,
    private val readPhoto: (String, String) -> String? = { _, _ -> null }
) : AnimalDetailRepository {
    override suspend fun loadDetail(animalId: String): AnimalDetail = try {
        online.loadDetail(animalId)
    } catch (e: Exception) {
        if (!isNetworkFailure(e)) throw e
        val (ranch, snapshot) = source.load() ?: throw e
        val dto = snapshot.detail(animalId) ?: throw AnimalDetailNotFoundException()
        dto.toAnimalDetail(animalId, ranch, readPhoto(ranch.ranchId, animalId)).copy(
            canEdit = ranch.canEdit && snapshot.canEdit, savedOfflineAt = snapshot.savedAt,
            pendingSync = animalId in snapshot.pendingIds)
    }
}

/** Contexto del editor armado con la copia, igual que lo arma la API (HU-17). */
fun RanchSnapshot.editorContext(animalId: String?, ranch: RanchAccessDto,
                                readPhoto: (String, String) -> String? = { _, _ -> null }): AnimalEditorContext? {
    if (!(ranch.canEdit && canEdit)) return AnimalEditorContext(ranchId, ranchName, false, emptyList(), breeds = emptyList())
    val records = records().map { it.toRecord() }
    val existing = animalId?.let { id -> records.firstOrNull { it.id == id && !it.isExternal } ?: return null }
    return AnimalEditorContext(ranchId, ranchName, true, records,
        existing?.let { it.copy(form = it.form.copy(photoPath = readPhoto(ranchId, it.id))) },
        breeds = breeds.map { it.name }, breedIds = breeds.associate { it.name to it.id })
}
