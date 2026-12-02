package com.arete.app.sabana

import okhttp3.ResponseBody.Companion.toResponseBody

import androidx.lifecycle.ViewModelStore
import com.arete.app.data.model.SabanaContext
import com.arete.app.data.model.SabanaDocument
import com.arete.app.data.model.SabanaReady
import com.arete.app.data.model.SabanaRequest
import com.arete.app.data.repository.SabanaRepository
import com.arete.app.ui.screens.sabana.SabanaViewModel
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SabanaViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val online = MutableStateFlow(true)
    private val identity = MutableStateFlow<String?>("session-a")
    private var context = SabanaContext("ranch-a", "Rancho A", "session-a", true)
    private val requests = mutableListOf<SabanaRequest>()
    private var loadFailure: Exception? = null
    private var generateHandler: suspend (SabanaRequest) -> SabanaReady = {
        SabanaReady(context, SabanaDocument("archivo.xlsx", byteArrayOf(1, 2)))
    }
    private val repository = object : SabanaRepository {
        override suspend fun getContext(): SabanaContext {
            loadFailure?.let { throw it }
            return context
        }
        override suspend fun generate(request: SabanaRequest): SabanaReady {
            requests += request
            return generateHandler(request)
        }
    }
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }
    private fun model() = SabanaViewModel(repository, online, identity, dispatcher).also { store.put("sabana", it) }

    @Test fun validBirthDateRangeAndInactiveChoiceReachRepository() = runTest(dispatcher) {
        val model = model(); runCurrent()
        model.changeFrom("2026-01-01"); model.changeTo("2026-11-29")
        model.changeIncludeInactive(true); model.generate(); runCurrent()
        assertEquals(SabanaRequest(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 29), true), requests.single())
        assertNotNull(model.state.value.ready)
        assertFalse(model.state.value.isGenerating)
    }

    @Test fun emptyDateRangeMeansAllBirthDates() = runTest(dispatcher) {
        val model = model(); runCurrent(); model.generate(); runCurrent()
        assertEquals(SabanaRequest(), requests.single())
    }

    @Test fun invalidPartialAndReversedDatesNeverSendRequest() = runTest(dispatcher) {
        val model = model(); runCurrent()
        model.changeFrom("2026-02-30"); model.changeTo("2026-03-01"); model.generate(); runCurrent()
        assertTrue(model.state.value.error!!.contains("AAAA-MM-DD"))
        model.changeFrom("2026-02-28"); model.changeTo(""); model.generate(); runCurrent()
        assertEquals("Completa ambas fechas o deja ambas vacías.", model.state.value.error)
        model.changeTo("2026-01-01"); model.generate(); runCurrent()
        assertEquals("La fecha inicial no puede ser posterior a la final.", model.state.value.error)
        model.changeFrom("0000-01-01"); model.changeTo("0000-12-31"); model.generate(); runCurrent()
        assertTrue(model.state.value.error!!.contains("AAAA-MM-DD"))
        assertTrue(requests.isEmpty())
    }

    @Test fun offlineNeverGeneratesAndDisplaysExactRequiredMessage() = runTest(dispatcher) {
        online.value = false
        val model = model(); runCurrent(); model.generate(); runCurrent()
        assertEquals(SabanaViewModel.OFFLINE_MESSAGE, model.state.value.error)
        assertTrue(requests.isEmpty())
    }

    @Test fun lackOfExportPermissionNeverCallsGenerator() = runTest(dispatcher) {
        context = context.copy(canExport = false)
        val model = model(); runCurrent(); model.generate(); runCurrent()
        assertFalse(model.state.value.context!!.canExport)
        assertTrue(requests.isEmpty())
        assertNull(model.state.value.ready)
    }

    @Test fun duplicateTapIsIgnoredAndFormChangesInvalidatePreviousFile() = runTest(dispatcher) {
        val delayed = CompletableDeferred<SabanaReady>()
        generateHandler = { delayed.await() }
        val model = model(); runCurrent(); model.generate(); model.generate(); runCurrent()
        assertEquals(1, requests.size)
        delayed.complete(SabanaReady(context, SabanaDocument("uno.xlsx", byteArrayOf(1)))); runCurrent()
        assertNotNull(model.state.value.ready)
        model.changeIncludeInactive(true)
        assertNull(model.state.value.ready)
    }

    @Test fun lateResponseAfterSessionChangeCannotRestoreFileOrRanch() = runTest(dispatcher) {
        val oldContext = context
        val delayed = CompletableDeferred<SabanaReady>()
        generateHandler = { withContext(NonCancellable) { delayed.await() } }
        val model = model(); runCurrent(); model.generate(); runCurrent()
        identity.value = "session-b"; runCurrent()
        delayed.complete(SabanaReady(oldContext, SabanaDocument("privado.xlsx", byteArrayOf(1)))); runCurrent()
        assertTrue(model.state.value.sessionInvalidated)
        assertNull(model.state.value.ready)
        assertNull(model.state.value.context)
        model.load(); model.generate(); runCurrent()
        assertEquals(1, requests.size)
    }

    @Test fun lateResponseAfterFilterChangeIsDiscarded() = runTest(dispatcher) {
        val delayed = CompletableDeferred<SabanaReady>()
        generateHandler = { withContext(NonCancellable) { delayed.await() } }
        val model = model(); runCurrent(); model.generate(); runCurrent()
        model.changeFrom("2026-01-01")
        delayed.complete(SabanaReady(context, SabanaDocument("anterior.xlsx", byteArrayOf(1)))); runCurrent()
        assertNull(model.state.value.ready)
        assertEquals("2026-01-01", model.state.value.from)
        assertFalse(model.state.value.isGenerating)
    }

    @Test fun delayedFirstSessionEmissionCannotKeepFileFromAnotherContext() = runTest(dispatcher) {
        val delayedIdentity = MutableSharedFlow<String?>()
        val model = SabanaViewModel(repository, online, delayedIdentity, dispatcher)
        store.put("sabana", model)
        runCurrent(); model.generate(); runCurrent()
        assertNotNull(model.state.value.ready)
        delayedIdentity.emit("another-session"); runCurrent()
        assertTrue(model.state.value.sessionInvalidated)
        assertNull(model.state.value.ready)
        assertNull(model.state.value.context)
    }

    @Test fun losingNetworkCancelsGenerationWithoutPublishingLateFile() = runTest(dispatcher) {
        val delayed = CompletableDeferred<SabanaReady>()
        generateHandler = { withContext(NonCancellable) { delayed.await() } }
        val model = model(); runCurrent(); model.generate(); runCurrent()
        online.value = false; runCurrent()
        delayed.complete(SabanaReady(context, SabanaDocument("anterior.xlsx", byteArrayOf(1)))); runCurrent()
        assertEquals(SabanaViewModel.OFFLINE_MESSAGE, model.state.value.error)
        assertNull(model.state.value.ready)
    }

    @Test fun responseForDifferentRanchIsRejected() = runTest(dispatcher) {
        generateHandler = { SabanaReady(context.copy(ranchId = "ranch-b"), SabanaDocument("b.xlsx", byteArrayOf(1))) }
        val model = model(); runCurrent(); model.generate(); runCurrent()
        assertNull(model.state.value.ready)
        assertTrue(model.state.value.sessionInvalidated)
    }

    @Test fun unchangedIdentityDoesNotInvalidateDownloadedFile() = runTest(dispatcher) {
        val model = model(); runCurrent(); model.generate(); runCurrent()
        identity.value = "session-a"; runCurrent()
        assertNotNull(model.state.value.ready)
        assertFalse(model.state.value.sessionInvalidated)
        online.value = false; runCurrent()
        assertNotNull(model.state.value.ready) // Guardar/compartir el archivo existente no necesita generar otro.
    }

    @Test fun serverErrorNeverShowsFakeSuccessAndKeepsFilters() = runTest(dispatcher) {
        generateHandler = { throw httpError(500) }
        val model = model(); runCurrent()
        model.changeFrom("2026-01-01"); model.changeTo("2026-02-01")
        model.generate(); runCurrent()
        assertNull(model.state.value.ready)
        assertEquals("2026-01-01", model.state.value.from)
        assertEquals("No pudimos generar la Sábana. Inténtalo de nuevo.", model.state.value.error)
    }

    @Test fun serverPermissionAndAccessErrorsAreExplained() = runTest(dispatcher) {
        val model = model(); runCurrent()
        generateHandler = { throw httpError(403) }
        model.generate(); runCurrent()
        assertEquals("No tienes permiso para exportar en este rancho.", model.state.value.error)
        generateHandler = { throw httpError(404) }
        model.generate(); runCurrent()
        assertEquals("Ya no tienes acceso a este rancho. Vuelve a abrir la Sábana.", model.state.value.error)
    }

    private fun httpError(code: Int) = retrofit2.HttpException(retrofit2.Response.error<Any>(code,
        "{}".toResponseBody(null)))

    @Test fun contextFailureCanRetryWithoutCreatingFile() = runTest(dispatcher) {
        loadFailure = IOException()
        val model = model(); runCurrent()
        assertNull(model.state.value.context)
        assertFalse(model.state.value.isLoading)
        loadFailure = null; model.load(); runCurrent()
        assertEquals(context, model.state.value.context)
        assertTrue(requests.isEmpty())
    }
}
