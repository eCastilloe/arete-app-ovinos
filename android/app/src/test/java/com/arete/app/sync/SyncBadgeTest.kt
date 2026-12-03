package com.arete.app.sync

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.arete.app.data.local.entity.PendingOperationEntity
import com.arete.app.data.model.*
import com.arete.app.ui.screens.animal.AnimalDetailViewModel
import com.arete.app.ui.screens.inventory.InventoryViewModel
import com.arete.app.ui.navigation.AppRoutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** HU-43: estado de sincronización por registro y su cambio en pantalla sin recargar. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncBadgeTest {
    private val now = Instant.parse("2026-12-02T18:00:00Z")
    private val dispatcher = StandardTestDispatcher()
    private val viewModels = ViewModelStore()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { viewModels.clear(); Dispatchers.resetMain() }

    private fun op(seq: Long, entityId: String, status: String, type: String = "crear", code: String? = null,
                   detail: String? = null, resolvedAt: Instant? = null) =
        pending("op-$seq").copy(sequence = seq, entityId = entityId, operationType = type, status = status,
            resultCode = code, resultDetail = detail, resolvedAt = resolvedAt?.toEpochMilli())

    @Test fun eachRecordShowsTheStateOfItsLastOperation() {
        val badges = syncBadges(listOf(
            op(1, "a", PendingOperationEntity.STATUS_SYNCED, resolvedAt = now.minusSeconds(60)),
            op(2, "a", PendingOperationEntity.STATUS_PENDING, type = "actualizar"),
            op(3, "b", PendingOperationEntity.STATUS_PENDING),
            op(4, "b", PendingOperationEntity.STATUS_SYNCED, type = "actualizar", resolvedAt = now.minusSeconds(60))
        ), now)
        assertEquals(SyncState.PENDING, badges["a"]?.state)
        assertEquals(SyncState.SYNCED, badges["b"]?.state)
        assertEquals("Pendiente de sincronizar", badges["a"]?.label)
        assertEquals("Sincronizado", badges["b"]?.label)
    }

    @Test fun syncedCountsFromTheServerAnswerNotFromTheCapture() {
        // Capturado hace días sin señal (capturedAt del 28 nov) y aceptado hace un momento: sí lleva la marca.
        val recent = op(1, "a", PendingOperationEntity.STATUS_SYNCED, resolvedAt = now.minusSeconds(300))
        val old = op(2, "b", PendingOperationEntity.STATUS_SYNCED, resolvedAt = now.minus(SyncedBadgeWindow).minusSeconds(1))
        val badges = syncBadges(listOf(recent, old), now)
        assertEquals(SyncState.SYNCED, badges["a"]?.state)
        assertNull(badges["b"])
        // Filas de antes de la v4 (sin hora de respuesta) caen a la hora de captura.
        assertNull(syncBadges(listOf(op(3, "c", PendingOperationEntity.STATUS_SYNCED)), now)["c"])
    }

    @Test fun rejectedShowsTheReason() {
        val badges = syncBadges(listOf(
            op(1, "a", PendingOperationEntity.STATUS_REJECTED, code = "DATOS_INVALIDOS", detail = "El folio ya está en uso."),
            op(2, "b", PendingOperationEntity.STATUS_REJECTED, code = "SIN_ACCESO"),
            op(3, "c", PendingOperationEntity.STATUS_CONFLICT, type = "actualizar", code = "VERSION")
        ), now)
        assertEquals("No se pudo enviar: El folio ya está en uso", badges["a"]?.label)
        assertEquals("ya no tienes acceso a este rancho", badges["b"]?.reason)
        assertEquals(SyncState.REJECTED, badges["c"]?.state)
        assertTrue(badges["c"]!!.reason!!.contains("otra persona"))
    }

    @Test fun anAnimalShowsTheMostUrgentOfItsRecords() {
        // Un pesaje rechazado no queda tapado por una edición pendiente del mismo animal.
        val owners = mapOf("w-1" to "a", "w-2" to "b")
        val badges = syncBadges(listOf(
            op(1, "a", PendingOperationEntity.STATUS_PENDING, type = "actualizar"),
            op(2, "w-1", PendingOperationEntity.STATUS_REJECTED, code = "DATOS_INVALIDOS").copy(entityName = "pesaje"),
            op(3, "b", PendingOperationEntity.STATUS_SYNCED, type = "actualizar", resolvedAt = now.minusSeconds(60)),
            op(4, "w-2", PendingOperationEntity.STATUS_PENDING).copy(entityName = "pesaje")
        ), now) { if (it.entityName == "pesaje") owners[it.entityId] else it.entityId }
        assertEquals(SyncState.REJECTED, badges["a"]?.state)
        assertEquals("No se pudo enviar el pesaje: el servidor no aceptó los datos capturados", badges["a"]?.label)
        assertEquals(SyncState.PENDING, badges["b"]?.state)
        assertNull(badges["w-1"])
    }

    private fun animal(id: String, folio: String) = InventoryAnimal(id, "ranch-1", folio, sex = AnimalSex.FEMALE,
        category = AnimalCategory.EWE, breed = "Dorper")

    @Test fun inventoryRowChangesToSyncedWithoutReloading() = runTest(dispatcher) {
        val badges = MutableStateFlow(mapOf("a-1" to SyncBadge(SyncState.PENDING)))
        var loads = 0
        val model = InventoryViewModel({
            loads++
            InventorySnapshot("ranch-1", "Rancho Uno", listOf(animal("a-1", "A1")), syncBadges = badges.value)
        }, SavedStateHandle(), syncBadges = { ranchId -> assertEquals("ranch-1", ranchId); badges })
        viewModels.put("inventario", model)
        assertEquals(SyncState.PENDING, model.state.first { !it.isLoading }.syncBadges["a-1"]?.state)

        // El SyncWorker guarda la respuesta del servidor: la fila cambia sola.
        badges.value = mapOf("a-1" to SyncBadge(SyncState.SYNCED))
        runCurrent()
        assertEquals(SyncState.SYNCED, model.state.value.syncBadges["a-1"]?.state)
        badges.value = mapOf("a-1" to SyncBadge(SyncState.REJECTED, "el servidor rechazó el cambio"))
        runCurrent()
        assertEquals(SyncState.REJECTED, model.state.value.syncBadges["a-1"]?.state)
        assertEquals(1, loads)
    }

    @Test fun detailNoticeChangesWithoutReloading() = runTest(dispatcher) {
        val badges = MutableStateFlow(mapOf("a-1" to SyncBadge(SyncState.PENDING)))
        val record = AnimalRecord(id = "a-1", ranchId = "ranch-1", version = 1, form = AnimalForm(clientId = "a-1", folio = "A1"))
        val model = AnimalDetailViewModel({ AnimalDetail(record, "Rancho Uno", "Desconocida", "Desconocido",
                canEdit = true, isDemo = false, syncBadge = badges.value["a-1"]) },
            SavedStateHandle(mapOf(AppRoutes.ARG_ANIMAL_ID to "a-1")), syncBadges = { badges })
        viewModels.put("ficha", model)
        assertTrue(model.state.first { !it.loading }.detail!!.pendingSync)

        badges.value = mapOf("a-1" to SyncBadge(SyncState.SYNCED))
        runCurrent()
        assertEquals(SyncState.SYNCED, model.state.value.detail?.syncBadge?.state)
        assertFalse(model.state.value.detail!!.pendingSync)
    }
}
