package com.arete.app.ranch

import com.arete.app.auth.*
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.dto.*
import com.arete.app.data.remote.TeamApiService
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import com.arete.app.data.repository.*
import com.arete.app.alerts.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class ActiveRanchTest {
    private fun ranch(id: String, role: String = "productor") = RanchAccessDto(id, "Rancho $id", role, "rancho", true, true, true, false)
    private val a = ranch("a")
    private val b = ranch("b")
    private fun session(ranches: List<RanchAccessDto> = listOf(a, b)) = testSession().withUser(CurrentUserDto("test-user", ranches))
    private fun active(store: MemorySessions, refresh: suspend () -> Unit = {}) = ActiveRanchRepository(store, refresh, { TEST_NOW })
    private suspend fun rejected(action: suspend () -> Unit) {
        try { action(); fail("Debió rechazar el cambio") } catch (_: IllegalStateException) { }
    }

    @Test fun `con B activo inventario ficha y equipo usan B`() = runBlocking {
        // Sesión sin vencimiento: RemoteTeamRepository la valida con el reloj real.
        val store = MemorySessions(AuthSession("access", "refresh", Long.MAX_VALUE, Long.MAX_VALUE,
            userId = "test-user", ranches = listOf(a, b), activeRanchId = "a"))
        val repo = active(store)
        repo.choose("b")
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // Mi equipo (HU-12): no hace peticiones para saber el acceso; solo lee la sesión.
            val api = Retrofit.Builder().baseUrl("https://example.invalid/")
                .addConverterFactory(GsonConverterFactory.create()).build().create(TeamApiService::class.java)
            val team = RemoteTeamRepository(api, store, {}, appScope)
            assertEquals("b", team.currentAccess().ranchId)

            // Inventario (HU-18 + HU-12): la consulta y los permisos son del mismo rancho.
            val inventory = PermissionInventoryRepository(scopedInventory(repo) { scope ->
                InventoryRepository { InventorySnapshot(scope.ranches().single().ranchId, "Rancho b", emptyList(), canEdit = true) }
            }, team)
            assertEquals("b", inventory.load().ranchId)

            // Ficha (HU-20): recibe solo el rancho activo.
            assertEquals(listOf("b"), repo.scope().ranches().map { it.ranchId })
        } finally {
            appScope.cancel()
        }
    }
    @Test fun `la ficha se descarta si el rancho cambia mientras responde`() = runBlocking {
        val store = MemorySessions(session())
        val repo = active(store)
        val detail = scopedDetail(repo.scope(), AnimalDetailRepository { id ->
            repo.choose("b")
            AnimalDetail(AnimalRecord(id, "a", AnimalForm()), "Rancho a", "", "", false, false)
        })
        try { detail.loadDetail("animal-1"); fail("Debió descartar la ficha del rancho anterior") }
        catch (_: RanchChangedException) { }
    }
    @Test fun `un productor con uno y un encargado no ven selector`() = runBlocking {
        assertFalse(active(MemorySessions(session(listOf(a)))).requireCurrent().canChoose)
        val workers = MemorySessions(session(listOf(ranch("a", "encargado"), ranch("b", "encargado"))))
        assertFalse(active(workers).requireCurrent().canChoose)
        rejected { active(workers).choose("b") }
    }
    @Test fun `productor admin tecnico pueden elegir un rancho autorizado`() = runBlocking {
        for (role in listOf("productor", "admin", "tecnico")) {
            val store = MemorySessions(session(listOf(ranch("a", role), ranch("b", role))))
            var validated = 0
            val repo = active(store) { validated++ }
            repo.choose("b")
            assertEquals("b", repo.requireCurrent().ranch.ranchId)
            assertEquals(1, validated)
            assertEquals(1L, store.getSession()!!.ranchRevision)
        }
    }
    @Test fun `no inventa acceso a un ID externo`() = runBlocking {
        val store = MemorySessions(session())
        rejected { active(store).choose("externo") }
        assertEquals("a", store.getSession()!!.activeRanchId)
    }
    @Test fun `revalida acceso y rechaza destino revocado`() = runBlocking {
        val store = MemorySessions(session())
        val repo = active(store) { store.saveSession(store.getSession()!!.withUser(CurrentUserDto("test-user", listOf(a)))) }
        rejected { repo.choose("b") }
        assertEquals("a", repo.requireCurrent().ranch.ranchId)
    }
    @Test fun `fallo de red conserva seleccion anterior`() = runBlocking {
        val store = MemorySessions(session())
        try { active(store) { throw IOException() }.choose("b"); fail() } catch (_: IOException) { }
        assertEquals("a", store.getSession()!!.activeRanchId)
    }
    @Test fun `logout durante comprobacion no revive sesion`() = runBlocking {
        val store = MemorySessions(session())
        rejected { active(store) { store.saveSession(null) }.choose("b") }
        assertNull(store.getSession())
    }
    @Test fun `reordenar permisos no cambia seleccion y quitarla invalida visita`() = runBlocking {
        val store = MemorySessions(session())
        val repo = active(store)
        repo.choose("b")
        val old = repo.requireCurrent()
        store.saveSession(store.getSession()!!.withUser(CurrentUserDto("test-user", listOf(b, a))))
        repo.ensureCurrent(old)
        store.saveSession(store.getSession()!!.withUser(CurrentUserDto("test-user", listOf(a))))
        rejected { repo.ensureCurrent(old) }
        assertEquals("a", repo.requireCurrent().ranch.ranchId)
    }
    @Test fun `descarta respuesta tardia incluso en recorrido A B A`() = runBlocking {
        val repo = active(MemorySessions(session()))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val inventory = scopedInventory(repo) { InventoryRepository {
            started.complete(Unit); finish.await(); InventorySnapshot("a", "Rancho a", emptyList())
        } }
        val request = async { runCatching { inventory.load() } }
        started.await(); repo.choose("b"); repo.choose("a"); finish.complete(Unit)
        assertTrue(request.await().exceptionOrNull() is RanchChangedException)
    }
    @Test fun `cada consulta nueva recibe solo el rancho seleccionado`() = runBlocking {
        val repo = active(MemorySessions(session()))
        val requested = mutableListOf<String>()
        val inventory = scopedInventory(repo) { scope -> InventoryRepository {
            val ranch = scope.ranches().single()
            requested += ranch.ranchId
            InventorySnapshot(ranch.ranchId, ranch.name, emptyList())
        } }
        inventory.load(); repo.choose("b"); inventory.load()
        assertEquals(listOf("a", "b"), requested)
    }
    @Test fun `formulario viejo no llama a guardar despues del cambio`() = runBlocking {
        val repo = active(MemorySessions(session()))
        var writes = 0
        val editor = scopedEditor(repo.scope(), object : AnimalEditorRepository {
            override suspend fun loadEditor(animalId: String?) = AnimalEditorContext("a", "Rancho a", true, emptyList())
            override suspend fun save(animalId: String?, form: AnimalForm, expectedVersion: Int?): AnimalRecord {
                writes++; return AnimalRecord("animal", "a", form)
            }
        })
        editor.loadEditor(null); repo.choose("b")
        rejected { editor.save(null, AnimalForm(), null) }
        assertEquals(0, writes)
    }
    @Test fun `cambio de permisos invalida formulario aunque conserve rancho`() = runBlocking {
        val store = MemorySessions(session())
        val repo = active(store)
        val scope = repo.scope(); scope.check()
        store.saveSession(store.getSession()!!.withUser(CurrentUserDto("test-user", listOf(a.copy(canEdit = false), b))))
        rejected { scope.check() }
    }
    @Test fun `sin ranchos o sesion vencida no da contexto`() = runBlocking {
        assertNull(active(MemorySessions(session(emptyList()))).current())
        assertNull(active(MemorySessions(session().copy(refreshExpiresAt = 0))).current())
        assertFalse(active(MemorySessions(AuthSession.demo())).requireCurrent().canChoose)
    }
    @Test fun `avisos de otro rancho o de una visita anterior se descartan`() = runBlocking {
        val repo = active(MemorySessions(session()))
        val input = AlertInput("a", emptyList(), emptyList(), AlertSettings())
        assertNull(ScopedAlertDataSource(repo) { input.copy(ranchId = "externo") }.load())
        val source = ScopedAlertDataSource(repo) { repo.choose("b"); repo.choose("a"); input }
        assertNull(source.load())
    }
    @Test fun `recarga avisos y cancela los anteriores al cambiar rancho`() = runBlocking {
        val repo = active(MemorySessions(session()))
        val visible = mutableSetOf<String>()
        var loads = 0
        val source = ScopedAlertDataSource(repo) {
            loads++
            val id = repo.requireCurrent().ranch.ranchId
            AlertInput(id, listOf(ExpectedBirth(id, "hembra-$id", id, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))), emptyList(), AlertSettings())
        }
        val runner = AlertRunner(source, object : ShownAlertStore {
            var data = emptyMap<String, LocalDate>()
            override fun shown() = data
            override fun replace(shown: Map<String, LocalDate>) { data = shown }
        }, object : AlertPresenter {
            override fun show(alert: Alert): Boolean { visible += alert.key; return true }
            override fun cancel(key: String) { visible -= key }
        })
        val now = java.time.Instant.parse("2026-11-19T13:00:00Z")
        runner.run(now); assertTrue(visible.contains("MOVE_TO_BIRTH_PEN:a"))
        repo.choose("b"); runner.clear(); runner.run(now)
        assertEquals(setOf("MOVE_TO_BIRTH_PEN:b"), visible)
        assertEquals(2, loads)
    }
}
