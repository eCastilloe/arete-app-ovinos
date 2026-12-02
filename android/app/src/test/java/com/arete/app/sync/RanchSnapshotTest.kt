package com.arete.app.sync

import com.arete.app.data.local.dao.RanchSnapshotDao
import com.arete.app.data.local.entity.RanchSnapshotEntity
import com.arete.app.data.model.*
import com.arete.app.data.remote.SnapshotApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.remote.dto.apiBody
import com.arete.app.data.repository.*
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate

class RanchSnapshotTest {
    private val ranch = RanchAccessDto("ranch-1", "Rancho Uno", "productor", "propietario", true, true, true, true)
    private val savedAt = Instant.parse("2026-12-01T16:30:00Z")

    private class MemorySnapshots : RanchSnapshotDao {
        val rows = mutableMapOf<Pair<String, String>, RanchSnapshotEntity>()
        override suspend fun save(snapshot: RanchSnapshotEntity) { rows[snapshot.userId to snapshot.ranchId] = snapshot }
        override suspend fun find(userId: String, ranchId: String) = rows[userId to ranchId]
    }

    private class Api(val pages: List<JsonObject>) : SnapshotApiService {
        val requested = mutableListOf<Int>()
        override suspend fun breeds() = JsonArray().apply {
            add(JsonObject().apply { addProperty("id", 42); addProperty("nombre", "Dorper") })
            add(JsonObject().apply { addProperty("id", 7); addProperty("nombre", "Katahdin") })
        }
        override suspend fun animals(ranchId: String, page: Int, pageSize: Int, situation: String): JsonObject {
            requested += page
            return pages[page - 1]
        }
    }

    private fun animal(id: String, folio: String, ranchId: String = "ranch-1", sex: String = "H", version: Int = 1) = JsonObject().apply {
        addProperty("id", id); addProperty("rancho_id", ranchId); addProperty("folio", folio)
        addProperty("sexo", sex); addProperty("categoria", if (sex == "H") "vientre" else "semental")
        addProperty("version", version); addProperty("situacion", "activo"); addProperty("es_externo", false)
        addProperty("raza", "Dorper"); addProperty("raza_id", 42); addProperty("color", "Blanco")
        addProperty("fecha_nacimiento", "2022-03-02"); addProperty("motivo_ingreso", "registro_inicial")
        addProperty("ultimo_peso_kg", 40.0)
    }

    private fun page(number: Int, total: Int, vararg items: JsonObject, ranchId: String = "ranch-1") = JsonObject().apply {
        addProperty("rancho_id", ranchId); addProperty("rancho_nombre", "Rancho Uno"); addProperty("puede_editar", true)
        addProperty("total", total); addProperty("pagina", number); addProperty("tamano", 1000)
        add("items", JsonArray().apply { items.forEach(::add) })
    }

    private val dao = MemoryPendingOperations()
    private val snapshots = MemorySnapshots()
    private fun repository(vararg pages: JsonObject) = RanchSnapshotRepository(snapshots, dao, Api(pages.toList())) { savedAt }

    private val form = AnimalForm(clientId = "new-1", folio = "SIN-SENAL", breed = "Dorper", color = "Pinto",
        reason = EntryReason.INITIAL_REGISTRATION, birthDate = "01/06/2026",
        mother = ParentChoice(ParentKind.LOCAL, "m-1"))

    private suspend fun enqueue(type: String, entityId: String, payload: JsonObject, userId: String = "user-1", ranchId: String = "ranch-1") =
        dao.insert(pending("op-${dao.rows.value.size}", userId).copy(ranchId = ranchId, entityId = entityId,
            operationType = type, payload = payload.toString()))

    @Test fun downloadsEveryPageAndKeepsTheCopyPerUser() = runBlocking {
        val api = Api(listOf(page(1, 3, animal("m-1", "M1"), animal("a-1", "A1")), page(2, 3, animal("s-1", "S1", sex = "M"))))
        val repository = RanchSnapshotRepository(snapshots, dao, api) { savedAt }
        repository.download("user-1", ranch)

        assertEquals(listOf(1, 2), api.requested)
        val copy = repository.load("user-1", "ranch-1")!!
        assertEquals(listOf("M1", "A1", "S1"), copy.inventory().map { it.folio })
        assertEquals(listOf("Dorper", "Katahdin"), copy.breeds.map { it.name })
        assertEquals(savedAt, copy.savedAt)
        assertTrue(copy.canEdit)
        // Otra sesión del mismo celular no lee la copia de este usuario.
        assertNull(repository.load("user-2", "ranch-1"))
    }

    @Test fun incompleteOrForeignDownloadsAreNotSaved() = runBlocking {
        val foreign = runCatching { repository(page(1, 1, animal("x", "X", ranchId = "ranch-2"))).download("user-1", ranch) }
        assertTrue(foreign.isFailure)
        val emptyBeforeTotal = runCatching { repository(page(1, 2, animal("a-1", "A1")), page(2, 2)).download("user-1", ranch) }
        assertTrue(emptyBeforeTotal.isFailure)
        assertTrue(snapshots.rows.isEmpty())
    }

    @Test fun pendingCreateAndEditAppearOnTopOfTheCopy() = runBlocking {
        val repository = repository(page(1, 2, animal("m-1", "M1"), animal("a-1", "A1", version = 3)))
        repository.download("user-1", ranch)
        enqueue("crear", "new-1", form.apiBody(42, null))
        val edit = form.copy(clientId = "a-1", folio = "A1-EDITADO", breed = "Katahdin", mother = ParentChoice(ParentKind.EXTERNAL, reference = "EXT-9"))
        enqueue("actualizar", "a-1", edit.apiBody(7, 3))
        // Lo de otro usuario u otro rancho no se mezcla.
        enqueue("crear", "otro-usuario", form.copy(clientId = "otro-usuario").apiBody(42, null), userId = "user-2")
        enqueue("crear", "otro-rancho", form.copy(clientId = "otro-rancho").apiBody(42, null), ranchId = "ranch-2")

        val copy = repository.load("user-1", "ranch-1")!!
        assertEquals(setOf("new-1", "a-1"), copy.pendingIds)
        val created = copy.detail("new-1")!!.toRecord()
        assertEquals("SIN-SENAL", created.form.folio)
        assertEquals("Dorper", created.form.breed)
        assertEquals("m-1", created.form.mother.id)
        assertEquals("M1", copy.detail("new-1")!!.motherFolio)
        assertEquals(1, created.version)
        val edited = copy.detail("a-1")!!
        assertEquals("A1-EDITADO", edited.folio)
        assertEquals("Katahdin", edited.breed)
        assertTrue(edited.motherExternal)
        assertEquals("EXT-9", edited.motherFolio)
        // La segunda edición sin señal debe partir de la versión que dará el servidor.
        assertEquals(4, edited.version)
        assertNull(copy.detail("otro-usuario"))
        assertNull(copy.detail("otro-rancho"))
    }

    @Test fun inventoryUsesTheCopyOnlyWithoutSignal() = runBlocking {
        val repository = repository(page(1, 1, animal("a-1", "A1")))
        repository.download("user-1", ranch)
        val source = OfflineRanchSource({ ranch }, { "user-1" }, repository)

        val offline = OfflineInventoryRepository({ throw UnknownHostException("sin señal") }, source).load()
        assertEquals(listOf("A1"), offline.animals.map { it.folio })
        assertEquals(savedAt, offline.savedOfflineAt)
        assertTrue(offline.canEdit)

        // Otra falla (sesión vencida, permiso) no se oculta con datos guardados.
        val other = runCatching { OfflineInventoryRepository({ throw IllegalStateException("401") }, source).load() }
        assertTrue(other.exceptionOrNull() is IllegalStateException)
        // Sin copia se muestra el error de siempre.
        val noCopy = OfflineRanchSource({ ranch }, { "user-2" }, repository)
        val missing = runCatching { OfflineInventoryRepository({ throw UnknownHostException("sin señal") }, noCopy).load() }
        assertTrue(missing.exceptionOrNull() is UnknownHostException)
    }

    @Test fun detailWithoutSignalComesFromTheCopy() = runBlocking {
        val repository = repository(page(1, 2, animal("m-1", "M1"), animal("a-1", "A1")))
        repository.download("user-1", ranch)
        val offline = OfflineAnimalDetailRepository({ throw UnknownHostException("sin señal") },
            OfflineRanchSource({ ranch }, { "user-1" }, repository))

        val detail = offline.loadDetail("a-1")
        assertEquals("A1", detail.animal.form.folio)
        assertEquals("Rancho Uno", detail.ranchName)
        assertEquals(savedAt, detail.savedOfflineAt)
        assertFalse(detail.pendingSync)
        assertThrows(AnimalDetailNotFoundException::class.java) { runBlocking { offline.loadDetail("no-existe") } }
        Unit
    }

    @Test fun newAnimalCapturedWithoutSignalIsQueuedAndVisible() = runBlocking {
        // CA-14.1: sin señal, el editor abre con la copia, la captura queda en la cola y se ve en el inventario y la ficha.
        val repository = repository(page(1, 1, animal("m-1", "M1")))
        repository.download("user-1", ranch)
        val source = OfflineRanchSource({ ranch }, { "user-1" }, repository)
        val noSignal = object : AnimalEditorRepository {
            override suspend fun loadEditor(animalId: String?): AnimalEditorContext = throw UnknownHostException("sin señal")
            override suspend fun save(animalId: String?, form: AnimalForm, expectedVersion: Int?): AnimalRecord = throw UnknownHostException("sin señal")
        }
        val editor = OfflineAnimalEditorRepository(noSignal, OfflineQueue(dao, userSessions(), {}),
            today = { LocalDate.of(2026, 12, 1) },
            savedContext = { id -> source.load()?.let { (r, copy) -> copy.editorContext(id, r) } })

        val context = editor.loadEditor(null)
        assertEquals(listOf("Dorper", "Katahdin"), context.breeds)
        assertEquals(listOf("M1"), context.records.map { it.form.folio })
        val saved = runCatching { editor.save(null, form, null) }.exceptionOrNull()
        assertEquals("new-1", (saved as AnimalSavedOfflineException).animalId)
        assertEquals("crear", dao.rows.value.single().operationType)

        val inventory = OfflineInventoryRepository({ throw UnknownHostException("sin señal") }, source).load()
        assertEquals(listOf("M1", "SIN-SENAL"), inventory.animals.map { it.folio })
        assertEquals(setOf("new-1"), inventory.pendingSyncIds)
        val detail = OfflineAnimalDetailRepository({ throw UnknownHostException("sin señal") }, source).loadDetail("new-1")
        assertTrue(detail.pendingSync)
        assertEquals("M1", detail.motherLabel)
    }

    @Test fun editorCopyRespectsPermissionsAndMissingAnimals() = runBlocking {
        val repository = repository(page(1, 1, animal("a-1", "A1")))
        repository.download("user-1", ranch)
        val copy = repository.load("user-1", "ranch-1")!!
        assertFalse(copy.editorContext(null, ranch.copy(canEdit = false))!!.canEdit)
        assertNull(copy.editorContext("no-existe", ranch))
        assertEquals(1, copy.editorContext("a-1", ranch)!!.existing!!.version)
    }
}
