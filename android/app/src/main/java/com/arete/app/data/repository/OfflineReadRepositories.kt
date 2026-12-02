package com.arete.app.data.repository

import com.arete.app.data.model.AnimalDetail
import com.arete.app.data.model.AnimalEditorContext
import com.arete.app.data.model.InventorySnapshot
import com.arete.app.data.remote.dto.AnimalDetailDto
import com.arete.app.data.remote.dto.InventoryAnimalDto
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.OfflineAnimalEditorRepository.Companion.isNetworkFailure
import com.google.gson.Gson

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
            syncBadges = snapshot.syncBadges)
    }
}

/**
 * HU-43, con señal: el inventario de la API no sabe lo que sigue en la cola del celular. Aquí se
 * agregan las altas que el servidor todavía no tiene (pendientes o rechazadas, para que lo capturado
 * no desaparezca) y el estado de cada animal. Sin señal, la copia ya trae ambas cosas.
 */
class LocalChangesInventoryRepository(
    private val delegate: InventoryRepository,
    private val snapshots: RanchSnapshotRepository,
    private val userId: suspend () -> String?
) : InventoryRepository {
    override suspend fun load(): InventorySnapshot {
        val inventory = delegate.load()
        if (inventory.isDemo) return inventory
        val user = userId() ?: return inventory
        val present = inventory.animals.map { it.id }.toSet()
        val local = snapshots.localOnlyAnimals(user, inventory.ranchId)
            .map { Gson().fromJson(it, InventoryAnimalDto::class.java) }
            .filter { it.id !in present && it.ranchId == inventory.ranchId }
            .map { it.toInventoryAnimal() }
        return inventory.copy(animals = inventory.animals + local,
            syncBadges = snapshots.badges(user, inventory.ranchId))
    }
}

/**
 * HU-43, la ficha: con señal agrega el estado del animal y, si el servidor todavía no lo tiene
 * (alta pendiente o rechazada), la arma con lo capturado en el celular en lugar de decir "no disponible".
 * Esa ficha es de solo lectura: con señal, editar, dar de baja o registrar un parto irían a la API,
 * que todavía no tiene el animal (o lo rechazó).
 */
class LocalChangesDetailRepository(
    private val delegate: AnimalDetailRepository,
    private val activeRanch: suspend () -> RanchAccessDto,
    private val snapshots: RanchSnapshotRepository,
    private val userId: suspend () -> String?,
    private val readPhoto: (String, String) -> String? = { _, _ -> null }
) : AnimalDetailRepository {
    override suspend fun loadDetail(animalId: String): AnimalDetail {
        val detail = try {
            delegate.loadDetail(animalId)
        } catch (e: AnimalDetailNotFoundException) {
            return localOnly(animalId) ?: throw e
        }
        if (detail.isDemo) return detail
        val user = userId() ?: return detail
        val badge = snapshots.badges(user, detail.animal.ranchId)[animalId]
        return if (badge != null) detail.copy(syncBadge = badge) else detail
    }

    private suspend fun localOnly(animalId: String): AnimalDetail? {
        val user = userId() ?: return null
        val ranch = activeRanch()
        val json = snapshots.localOnlyAnimals(user, ranch.ranchId).firstOrNull { it.get("id")?.asString == animalId } ?: return null
        val dto = Gson().fromJson(json, AnimalDetailDto::class.java)
        return dto.toAnimalDetail(animalId, ranch, readPhoto(ranch.ranchId, animalId))
            .copy(syncBadge = snapshots.badges(user, ranch.ranchId)[animalId], canEdit = false, canCapture = false)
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
            syncBadge = snapshot.syncBadges[animalId])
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
