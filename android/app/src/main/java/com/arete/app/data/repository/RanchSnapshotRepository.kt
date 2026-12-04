package com.arete.app.data.repository

import com.arete.app.data.local.dao.PendingOperationDao
import com.arete.app.data.local.dao.RanchSnapshotDao
import com.arete.app.data.local.entity.PendingOperationEntity
import com.arete.app.data.local.entity.RanchSnapshotEntity
import com.arete.app.data.remote.SnapshotApiService
import com.arete.app.data.remote.dto.AnimalDetailDto
import com.arete.app.data.remote.dto.BreedDto
import com.arete.app.data.remote.dto.InventoryAnimalDto
import com.arete.app.data.remote.dto.RanchAccessDto
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.arete.app.data.model.SyncBadge
import com.arete.app.data.model.SyncState
import com.arete.app.data.model.syncBadges
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant

/** Copia guardada del rancho, con lo pendiente de enviar ya aplicado encima. */
data class RanchSnapshot(
    val ranchId: String,
    val ranchName: String,
    val canEdit: Boolean,
    val breeds: List<BreedDto>,
    val animals: List<JsonObject>,
    val savedAt: Instant,
    /** HU-43: estado de sincronización de lo capturado en este celular, por animal. */
    val syncBadges: Map<String, SyncBadge> = emptyMap()
) {
    /** Animales con un alta o edición que todavía no llega al servidor. */
    val pendingIds: Set<String> get() = syncBadges.filterValues { it.state == SyncState.PENDING }.keys

    fun detail(animalId: String): AnimalDetailDto? =
        animals.firstOrNull { it.text("id") == animalId }?.let { Gson().fromJson(it, AnimalDetailDto::class.java) }

    fun inventory(): List<InventoryAnimalDto> = animals.map { Gson().fromJson(it, InventoryAnimalDto::class.java) }

    fun records(): List<AnimalDetailDto> = animals.map { Gson().fromJson(it, AnimalDetailDto::class.java) }
}

/**
 * HU-42, descarga inicial: guarda el rancho activo completo cuando hay red y lo entrega sin señal.
 * La copia es por usuario; un rancho que la sesión ya no autoriza no se baja.
 */
class RanchSnapshotRepository(
    private val snapshots: RanchSnapshotDao,
    private val pending: PendingOperationDao,
    private val api: SnapshotApiService,
    private val now: () -> Instant = Instant::now
) {
    /** Baja razas y todas las páginas del inventario; solo guarda si la descarga quedó completa. */
    suspend fun download(userId: String, ranch: RanchAccessDto) {
        val breeds = api.breeds()
        check(breeds.size() > 0) { "Catálogo de razas vacío" }
        val animals = JsonArray()
        var ranchName = ranch.name
        var canEdit = ranch.canEdit
        var page = 1
        while (true) {
            val result = api.animals(ranch.ranchId, page)
            check(result.text("rancho_id") == ranch.ranchId && result.get("pagina")?.asInt == page) { "Página de otro rancho" }
            val items = result.getAsJsonArray("items")
            check(items.all { it.isJsonObject && it.asJsonObject.text("rancho_id") == ranch.ranchId }) { "Animal de otro rancho" }
            items.forEach(animals::add)
            ranchName = result.text("rancho_nombre") ?: ranchName
            canEdit = canEdit && result.get("puede_editar")?.asBoolean == true
            val total = result.get("total").asInt
            check(animals.size() <= total) { "Más animales que el total" }
            if (animals.size() == total) break
            check(items.size() > 0) { "Página vacía antes del total" }
            page++
        }
        snapshots.save(RanchSnapshotEntity(userId, ranch.ranchId, ranchName, canEdit,
            breeds.toString(), animals.toString(), now().toEpochMilli()))
    }

    suspend fun load(userId: String, ranchId: String): RanchSnapshot? {
        val saved = snapshots.find(userId, ranchId) ?: return null
        val breeds = breedsOf(saved)
        val animals = JsonParser.parseString(saved.animalsJson).asJsonArray.map { it.asJsonObject }
        val ops = pending.allFor(userId, ranchId, OfflineAnimalEditorRepository.ENTITY)
        val (merged, _) = applyPending(animals, breeds, ranchId, ops.filter(::keepsLocalData))
        return RanchSnapshot(ranchId, saved.ranchName, saved.canEdit, breeds, merged,
            Instant.ofEpochMilli(saved.savedAt), badges(userId, ranchId))
    }

    /**
     * HU-43, con señal: altas capturadas en el celular que el servidor todavía no tiene (pendientes)
     * o que rechazó. Se muestran con su estado para que lo capturado no desaparezca (CA-14.4).
     */
    suspend fun localOnlyAnimals(userId: String, ranchId: String): List<JsonObject> {
        val ops = pending.allFor(userId, ranchId, OfflineAnimalEditorRepository.ENTITY).filter(::keepsLocalData)
        val ids = ops.filter { it.operationType == "crear" }.map { it.entityId }.toSet()
        if (ids.isEmpty()) return emptyList()
        // Sobre la copia, para traducir raza y folio de los padres; sin copia quedan sin nombre.
        val saved = snapshots.find(userId, ranchId)
        val base = saved?.let { JsonParser.parseString(it.animalsJson).asJsonArray.map { a -> a.asJsonObject } }.orEmpty()
        // También las ediciones pendientes de esas altas, para que se vea lo último que se capturó.
        return applyPending(base, saved?.let(::breedsOf).orEmpty(), ranchId, ops).first
            .filter { it.text("id") in ids }
    }

    /**
     * Estado actual de cada animal según la cola del usuario en ese rancho: sus altas y ediciones,
     * sus pesajes (HU-34) y los partos en que es la madre (HU-26), como piden CA-14.1 y CA-14.4.
     */
    suspend fun badges(userId: String, ranchId: String): Map<String, SyncBadge> =
        syncBadges(BADGE_ENTITIES.flatMap { pending.allFor(userId, ranchId, it) }, now(), ::animalOf)

    /** Se emite de nuevo cada vez que la cola cambia: al encolar, al sincronizar o al rechazarse. */
    fun observeBadges(userId: String, ranchId: String): Flow<Map<String, SyncBadge>> =
        combine(BADGE_ENTITIES.map { pending.observeFor(userId, ranchId, it) }) { lists ->
            syncBadges(lists.flatMap { it }, now(), ::animalOf)
        }

    private fun breedsOf(saved: RanchSnapshotEntity) = Gson().fromJson(saved.breedsJson, Array<BreedDto>::class.java).toList()

    companion object {
        /** Lo que se captura en el celular y se marca en la ficha del animal al que pertenece. */
        private val BADGE_ENTITIES = listOf(OfflineAnimalEditorRepository.ENTITY,
            RemoteWeighingRepository.ENTITY, RemoteBirthRepository.ENTITY)

        /** El animal del registro: el mismo en un alta o edición, el pesado en un pesaje y la madre en un parto. */
        internal fun animalOf(op: PendingOperationEntity): String? = when (op.entityName) {
            OfflineAnimalEditorRepository.ENTITY -> op.entityId
            RemoteWeighingRepository.ENTITY -> payloadText(op, "animal_id")
            RemoteBirthRepository.ENTITY -> payloadText(op, "madre_id")
            else -> null
        }

        private fun payloadText(op: PendingOperationEntity, key: String): String? =
            runCatching { JsonParser.parseString(op.payload).asJsonObject.text(key) }.getOrNull()

        /**
         * Lo pendiente se aplica completo. De lo rechazado solo se conservan las altas: el servidor
         * no tiene ese animal y, sin ellas, lo capturado desaparecería. Una edición rechazada no
         * cambia la ficha del servidor; el animal solo lleva la marca con el motivo.
         */
        private fun keepsLocalData(op: PendingOperationEntity) = op.status == PendingOperationEntity.STATUS_PENDING ||
            (op.operationType == "crear" && op.status in setOf(PendingOperationEntity.STATUS_REJECTED, PendingOperationEntity.STATUS_CONFLICT))

        /**
         * Aplica, en orden de captura, las altas y ediciones que siguen en la cola. El payload es el
         * cuerpo del POST/PATCH; aquí se traduce a los campos de lectura (nombre de raza, folio de
         * los padres) y se adelanta la versión que dará el servidor, para que una segunda edición
         * sin señal parta de la versión correcta.
         */
        internal fun applyPending(animals: List<JsonObject>, breeds: List<BreedDto>, ranchId: String,
                                  ops: List<PendingOperationEntity>): Pair<List<JsonObject>, Set<String>> {
            val byId = LinkedHashMap<String, JsonObject>()
            animals.forEach { animal -> animal.text("id")?.let { byId[it] = animal.deepCopy() } }
            val pendingIds = linkedSetOf<String>()
            for (op in ops.sortedBy { it.sequence }) {
                if (op.ranchId != ranchId) continue
                val payload = runCatching { JsonParser.parseString(op.payload).asJsonObject }.getOrNull() ?: continue
                val target = when (op.operationType) {
                    "crear" -> JsonObject().apply {
                        addProperty("id", op.entityId); addProperty("rancho_id", ranchId)
                        addProperty("situacion", "activo"); addProperty("es_externo", false)
                        addProperty("nacimiento_bloqueado", false)
                    }
                    "actualizar" -> byId[op.entityId]?.deepCopy() ?: continue
                    else -> continue
                }
                for ((key, value) in payload.entrySet()) when (key) {
                    "id", "version", "madre_id", "madre_externa", "padre_id", "padre_externo" -> Unit
                    "raza_id" -> {
                        target.add(key, value)
                        val breed = value.takeUnless { it.isJsonNull }?.asInt?.let { id -> breeds.firstOrNull { it.id == id } }
                        target.addProperty("raza", breed?.name)
                    }
                    else -> target.add(key, value)
                }
                applyParent(target, payload, byId, "madre_id", "madre_externa", "madre_folio", "madre_es_externa")
                applyParent(target, payload, byId, "padre_id", "padre_externo", "padre_folio", "padre_es_externo")
                // El servidor crea con versión 1 y cada edición suma 1.
                val version = if (op.operationType == "crear") 1
                    else (payload.get("version")?.takeUnless { it.isJsonNull }?.asInt ?: target.get("version")?.asInt ?: 0) + 1
                target.addProperty("version", version)
                byId[op.entityId] = target
                pendingIds += op.entityId
            }
            return byId.values.toList() to pendingIds
        }

        private fun applyParent(target: JsonObject, payload: JsonObject, byId: Map<String, JsonObject>,
                                idKey: String, externalKey: String, folioKey: String, isExternalKey: String) {
            if (!payload.has(idKey) && !payload.has(externalKey)) return
            val local = payload.text(idKey)
            val external = payload.text(externalKey)
            when {
                local != null -> {
                    target.addProperty(idKey, local)
                    target.addProperty(folioKey, byId[local]?.text("folio"))
                    target.addProperty(isExternalKey, false)
                }
                // La lectura identifica al progenitor externo por su referencia; el id real lo asigna el servidor.
                external != null -> {
                    target.addProperty(idKey, "externo-pendiente")
                    target.addProperty(folioKey, external)
                    target.addProperty(isExternalKey, true)
                }
                else -> {
                    target.add(idKey, JsonNull.INSTANCE)
                    target.add(folioKey, JsonNull.INSTANCE)
                    target.addProperty(isExternalKey, false)
                }
            }
        }
    }
}

private fun JsonObject.text(key: String): String? = get(key)?.takeUnless { it.isJsonNull }?.asString
