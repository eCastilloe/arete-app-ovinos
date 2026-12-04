package com.arete.app.breeding

import androidx.lifecycle.ViewModelStore
import com.arete.app.birth.BirthFixtures
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.breeding.BreedingViewModel
import com.arete.app.ui.screens.breeding.DiagnosisViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class BreedingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()
    private var context = BreedingContext("rancho-1", "Rancho de prueba", "sesion-1",
        listOf(BirthFixtures.mother, BirthFixtures.animal("m-102", "102", AnimalSex.FEMALE)), listOf(BirthFixtures.male))
    private val event = BreedingEvent("e1", "m-101", "101", "MN", LocalDate.of(2026, 7, 1), null,
        "pendiente", "en_curso", LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))
    private var events = listOf(event)
    private var loadError: Exception? = null
    private var saveCalls = 0
    private var diagnosisCalls = 0
    private var gate: CompletableDeferred<Unit>? = null
    private var writeError: BreedingException? = null
    private val repository = object : BreedingRepository {
        override suspend fun load(): BreedingContext { loadError?.let { throw it }; return context }
        override suspend fun openEvents(context: BreedingContext) = events
        override suspend fun save(context: BreedingContext, form: BreedingForm): List<BreedingEvent> {
            saveCalls++
            gate?.await()
            writeError?.let { throw it }
            return form.selected.map { id -> event.copy(id = "e-$id", femaleId = id,
                folio = context.females.first { it.id == id }.form.folio) }
        }
        override suspend fun diagnose(context: BreedingContext, eventId: String, diagnosis: Diagnosis): BreedingEvent {
            diagnosisCalls++
            gate?.await()
            writeError?.let { throw it }
            return event.copy(status = diagnosis.code, result = if (diagnosis == Diagnosis.EMPTY) "sin_parto" else "en_curso")
        }
    }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { models.clear(); Dispatchers.resetMain() }

    private fun TestScope.breeding() = BreedingViewModel(repository, { BirthFixtures.today }, dispatcher)
        .also { models.put("breeding", it); advanceUntilIdle() }
    private fun TestScope.diagnosis() = DiagnosisViewModel(repository, dispatcher)
        .also { models.put("diagnosis", it); advanceUntilIdle() }

    @Test fun validatesBeforeSendingAndConfirmsEverySelectedFemaleOnce() = runTest(dispatcher) {
        val model = breeding()
        model.save()
        assertTrue(BreedingField.FEMALES in model.state.value.errors)
        assertEquals(0, saveCalls)
        model.toggle("m-101")
        model.toggle("m-102")
        gate = CompletableDeferred()
        model.save()
        model.save()
        runCurrent()
        assertEquals(1, saveCalls)
        assertTrue(model.state.value.saving)
        gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("101", "102"), model.state.value.saved!!.map { it.folio })
        model.save()
        assertEquals(1, saveCalls)
    }

    @Test fun ambiguousWritePreservesInputAndBlocksAnImmediateRetry() = runTest(dispatcher) {
        val model = breeding()
        model.toggle("m-101")
        writeError = BreedingException("Revisa los empadres antes de repetirlo.", true)
        model.save()
        advanceUntilIdle()
        assertEquals(setOf("m-101"), model.state.value.form.selected)
        assertTrue(model.state.value.reloadRequired)
        model.save()
        assertEquals(1, saveCalls)
        assertNull(model.state.value.saved)
    }

    @Test fun refreshingAnotherRanchClearsSelectionsAndPreviousSuccess() = runTest(dispatcher) {
        val model = breeding()
        model.toggle("m-101")
        model.change(model.state.value.form.copy(sireId = "m-287"))
        model.save()
        advanceUntilIdle()
        context = context.copy(ranchId = "otro", sessionId = "sesion-2", females = emptyList(), sires = emptyList())
        model.load()
        assertNull(model.state.value.context)
        assertNull(model.state.value.saved)
        advanceUntilIdle()
        assertTrue(model.state.value.form.selected.isEmpty())
        assertNull(model.state.value.form.sireId)
    }

    @Test fun emptyDiagnosisRemovesEventWhilePregnantKeepsIt() = runTest(dispatcher) {
        val model = diagnosis()
        model.diagnose(event, Diagnosis.PREGNANT)
        advanceUntilIdle()
        assertEquals("gestante", model.state.value.events.single().status)
        model.diagnose(model.state.value.events.single(), Diagnosis.EMPTY)
        advanceUntilIdle()
        assertTrue(model.state.value.events.isEmpty())
        assertTrue(model.state.value.notice!!.contains("se quitaron sus avisos"))
    }

    @Test fun failedDiagnosisKeepsEventAndDoesNotClaimSuccess() = runTest(dispatcher) {
        val model = diagnosis()
        writeError = BreedingException("El diagnóstico quedó guardado, pero no se pudieron quitar los avisos.", true)
        model.diagnose(event, Diagnosis.EMPTY)
        advanceUntilIdle()
        assertEquals(listOf(event), model.state.value.events)
        assertNull(model.state.value.notice)
        assertTrue(model.state.value.reloadRequired)
        model.diagnose(event, Diagnosis.EMPTY)
        assertEquals(1, diagnosisCalls)
    }

    @Test fun diagnosisIgnoresDoubleTapsAndStaleEvents() = runTest(dispatcher) {
        val model = diagnosis()
        model.diagnose(event.copy(id = "otro"), Diagnosis.EMPTY)
        assertEquals(0, diagnosisCalls)
        gate = CompletableDeferred()
        model.diagnose(event, Diagnosis.EMPTY)
        model.diagnose(event, Diagnosis.PREGNANT)
        runCurrent()
        assertEquals(1, diagnosisCalls)
        gate!!.complete(Unit)
        advanceUntilIdle()
        model.load()
        assertTrue(model.state.value.events.isEmpty())
        assertNull(model.state.value.notice)
        advanceUntilIdle()
    }

    @Test fun aFailedRefreshDoesNotWipeTheForm() = runTest(dispatcher) {
        // Sin señal al guardar y al actualizar; con señal de nuevo, lo capturado sigue ahí.
        val model = breeding()
        model.toggle("m-101")
        model.toggle("m-102")
        model.change(model.state.value.form.copy(sireId = "m-287"))
        loadError = BreedingException("Sin señal")
        model.load()
        advanceUntilIdle()
        assertNull(model.state.value.context)
        loadError = null
        model.load()
        advanceUntilIdle()
        assertEquals(setOf("m-101", "m-102"), model.state.value.form.selected)
        assertEquals("m-287", model.state.value.form.sireId)
    }
}
