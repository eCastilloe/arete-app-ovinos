package com.arete.app.genealogy

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.genealogy.GenealogyViewModel
import com.arete.app.ui.screens.genealogy.genealogySessionContext
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class GenealogyViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val viewModels = ViewModelStore()
    private val fixture = GenealogySnapshot(
        ranchId = "rancho", ranchName = "Rancho de prueba",
        animal = GenealogyAnimal("animal", "79", AnimalSex.FEMALE, AnimalSituation.ACTIVE),
        mother = GenealogyParent("Desconocida"), father = GenealogyParent("Desconocido"), births = emptyList()
    )
    private var calls = 0
    private var requestedId: String? = null
    private var load: suspend () -> GenealogySnapshot = { fixture }
    private val repository = object : GenealogyRepository {
        override suspend fun load(animalId: String): GenealogySnapshot {
            calls++
            requestedId = animalId
            return load()
        }
    }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { viewModels.clear(); Dispatchers.resetMain() }
    private fun model(id: String = "animal") = GenealogyViewModel(repository,
        SavedStateHandle(mapOf("animalId" to id)), dispatcher)

    @Test fun readsNavigationIdAndDoesNotDuplicatePendingRequests() = runTest(dispatcher) {
        val response = CompletableDeferred<GenealogySnapshot>()
        load = { response.await() }
        val model = model()
        model.retry()
        runCurrent()
        assertEquals("animal", requestedId)
        assertEquals(1, calls)
        assertTrue(model.state.value.isLoading)
        response.complete(fixture)
        runCurrent()
        assertEquals(fixture, model.state.value.snapshot)
        assertFalse(model.state.value.isLoading)
        assertNull(model.state.value.error)
    }

    @Test fun networkFailureCanBeRetriedWithoutInventingAFamily() = runTest(dispatcher) {
        load = { throw IOException("offline") }
        val model = model()
        runCurrent()
        assertNull(model.state.value.snapshot)
        assertTrue(model.state.value.error!!.contains("conexión"))
        load = { fixture }
        model.retry()
        runCurrent()
        assertEquals(2, calls)
        assertEquals(fixture, model.state.value.snapshot)
    }

    @Test fun reloadImmediatelyClearsPreviouslyVisibleDataEvenIfAccessWasRevoked() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        assertNotNull(model.state.value.snapshot)
        val response = CompletableDeferred<GenealogySnapshot>()
        load = { response.await() }
        model.retry()
        assertNull(model.state.value.snapshot)
        runCurrent()
        response.completeExceptionally(GenealogyAccessException())
        runCurrent()
        assertNull(model.state.value.snapshot)
        assertEquals("No tienes acceso a la familia de este animal.", model.state.value.error)
    }

    @Test fun authenticationAndResourceErrorsAreSafeAndDistinctFromServerFailure() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        for ((code, expected) in mapOf(
            401 to "Tu sesión venció. Vuelve a entrar.",
            403 to "No tienes acceso a la familia de este animal.",
            404 to "No tienes acceso a la familia de este animal.",
            503 to "El servicio no está disponible. Intenta de nuevo más tarde."
        )) {
            load = { throw HttpException(Response.error<Unit>(code, "private details".toResponseBody())) }
            model.retry()
            runCurrent()
            assertEquals(expected, model.state.value.error)
            assertNull(model.state.value.snapshot)
        }
    }

    @Test fun partialFamilyAndNoRanchNeverPublishPreviousSnapshot() = runTest(dispatcher) {
        val model = model()
        runCurrent()
        load = { throw GenealogyIncompleteException() }
        model.retry()
        runCurrent()
        assertTrue(model.state.value.error!!.contains("familia completa"))
        assertNull(model.state.value.snapshot)
        load = { throw NoAssignedRanchException() }
        model.retry()
        runCurrent()
        assertEquals("No tienes ranchos asignados.", model.state.value.error)
        assertNull(model.state.value.snapshot)
    }

    @Test fun mismatchedAnimalResponseIsNotDisplayed() = runTest(dispatcher) {
        load = { fixture.copy(animal = fixture.animal.copy(id = "other")) }
        val model = model()
        runCurrent()
        assertNull(model.state.value.snapshot)
        assertTrue(model.state.value.error!!.contains("acceso"))
    }

    @Test fun missingNavigationIdDoesNotCallRepository() = runTest(dispatcher) {
        val model = model("")
        runCurrent()
        assertEquals(0, calls)
        assertFalse(model.state.value.isLoading)
        assertEquals("No encontramos el animal. Vuelve a su ficha.", model.state.value.error)
    }

    private fun session() = AuthSession("access-1", "refresh-1", 1000, 2000,
        userId = "user-1", sessionId = "login-1",
        ranches = listOf(RanchAccessDto("rancho", "Rancho de prueba", "productor", "productor",
            true, true, true, false)))

    private fun sessionModel(sessions: MutableStateFlow<AuthSession?>): GenealogyViewModel =
        GenealogyViewModel(repository, SavedStateHandle(mapOf("animalId" to "animal")), dispatcher,
            sessions.map(::genealogySessionContext)).also { viewModels.put("genealogy", it) }

    @Test fun accountChangeDiscardsEvenALateNonCancellableResponse() = runTest(dispatcher) {
        val sessions = MutableStateFlow<AuthSession?>(session())
        val response = CompletableDeferred<GenealogySnapshot>()
        load = { withContext(NonCancellable) { response.await() } }
        val model = sessionModel(sessions)
        runCurrent()
        assertEquals(1, calls)
        sessions.value = session().copy(userId = "user-2", sessionId = "login-2")
        runCurrent()
        assertEquals("La sesión cambió. Vuelve a abrir la ficha.", model.state.value.error)
        assertNull(model.state.value.snapshot)
        assertFalse(model.state.value.canRetry)
        response.complete(fixture)
        runCurrent()
        assertNull(model.state.value.snapshot)
        model.retry()
        runCurrent()
        assertEquals(1, calls)
    }

    @Test fun rotatingTokensWithinTheSameSessionKeepsTheCurrentFamily() = runTest(dispatcher) {
        val sessions = MutableStateFlow<AuthSession?>(session())
        val model = sessionModel(sessions)
        runCurrent()
        sessions.value = session().copy(accessToken = "access-2", refreshToken = "refresh-2",
            accessExpiresAt = 3000, refreshExpiresAt = 4000)
        runCurrent()
        assertEquals(fixture, model.state.value.snapshot)
        assertNull(model.state.value.error)
        assertEquals(1, calls)
        assertTrue(model.state.value.canRetry)
    }

    @Test fun changingTheFirstRanchClearsAnAlreadyDisplayedFamily() = runTest(dispatcher) {
        val sessions = MutableStateFlow<AuthSession?>(session())
        val model = sessionModel(sessions)
        runCurrent()
        assertNotNull(model.state.value.snapshot)
        sessions.value = session().copy(ranches = session().ranches.map { it.copy(ranchId = "other-ranch") })
        runCurrent()
        assertNull(model.state.value.snapshot)
        assertFalse(model.state.value.canRetry)
        assertEquals("La sesión cambió. Vuelve a abrir la ficha.", model.state.value.error)
    }
}
