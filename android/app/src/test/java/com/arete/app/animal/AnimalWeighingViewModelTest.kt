package com.arete.app.animal

import androidx.lifecycle.SavedStateHandle
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.animal.AnimalWeighingViewModel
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
class AnimalWeighingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val today = LocalDate.of(2026, 12, 2)
    private fun animal(birthDate: String) = AnimalRecord("animal", "ranch",
        AnimalForm(folio = "312", sex = AnimalSex.MALE, birthDate = birthDate))
    private var context = WeighingContext(animal("06/08/2026"), "Rancho", "session", null)   // 118 días
    private val saved = mutableListOf<Pair<String, WeighingForm>>()
    private var answer: suspend () -> WeighingResult = { WeighingResult.SENT }
    private val repository = object : WeighingRepository {
        override suspend fun load(animalId: String) = context.also { assertEquals("animal", animalId) }
        override suspend fun save(context: WeighingContext, id: String, form: WeighingForm): WeighingResult {
            saved += id to form
            return answer()
        }
    }
    private val handle = SavedStateHandle(mapOf("animalId" to "animal"))

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }
    private fun model(state: SavedStateHandle = handle) = AnimalWeighingViewModel(repository, state, { today }, dispatcher)

    @Test fun loadPreselectsSuggestedTypeAndToday() = runTest(dispatcher) {
        val model = model(); runCurrent()
        val state = model.state.value
        assertFalse(state.loading)
        assertEquals(WeighingType.D120, state.suggested)
        assertEquals(WeighingType.D120, state.form.type)
        assertEquals("02/12/2026", state.form.date)
    }

    @Test fun registeredMilestonesAreExposed() = runTest(dispatcher) {
        context = context.copy(history = WeightHistory(listOf(WeightPoint("d120", today, 28.0, 110)), emptyList(), null, null))
        val model = model(); runCurrent()
        assertEquals(setOf(WeighingType.D120), model.state.value.registered)
        assertEquals(WeighingType.CONTROL, model.state.value.suggested)
        assertEquals(WeighingType.CONTROL, model.state.value.form.type)
    }

    @Test fun outOfRangeMilestoneWarnsBeforeSending() = runTest(dispatcher) {   // CA-08.2
        context = context.copy(animal = animal("19/08/2026"))   // 105 días
        val model = model(); runCurrent()
        model.change(model.state.value.form.copy(type = WeighingType.D120, weightKg = "28.5"))
        model.save(); runCurrent()
        assertEquals(AGE_WARNING, model.state.value.warning)
        assertTrue(saved.isEmpty())
        model.confirmWarning(); runCurrent()
        assertEquals(1, saved.size)
        assertNull(model.state.value.warning)
        assertEquals(WeighingResult.SENT, model.state.value.result)
    }

    @Test fun dismissWarningKeepsFormAndSendsNothing() = runTest(dispatcher) {
        context = context.copy(animal = animal("19/08/2026"))
        val model = model(); runCurrent()
        model.change(model.state.value.form.copy(type = WeighingType.D120, weightKg = "28.5"))
        model.save(); runCurrent()
        model.dismissWarning(); runCurrent()
        assertNull(model.state.value.warning)
        assertEquals("28.5", model.state.value.form.weightKg)
        assertTrue(saved.isEmpty())
    }

    @Test fun warningUsesFormDate() = runTest(dispatcher) {
        context = context.copy(animal = animal("30/07/2026"))   // 125 días hoy
        val model = model(); runCurrent()
        model.change(model.state.value.form.copy(type = WeighingType.D120, weightKg = "28", date = "22/11/2026"))   // 115 días
        model.save(); runCurrent()
        assertNull(model.state.value.warning)
        assertEquals(1, saved.size)
        val other = model(SavedStateHandle(mapOf("animalId" to "animal"))); runCurrent()
        other.change(other.state.value.form.copy(weightKg = "28", date = "12/11/2026"))   // 105 días: sugiere Control
        assertEquals(WeighingType.CONTROL, other.state.value.form.type)
        other.change(other.state.value.form.copy(type = WeighingType.D120))   // lo elige a mano (CA-08.2)
        other.save(); runCurrent()
        assertEquals(AGE_WARNING, other.state.value.warning)
    }

    // Regla A: la sugerencia usa la edad a la fecha del pesaje, también al cambiar la fecha.
    @Test fun suggestionFollowsFormDateUntilTypeIsChosenByHand() = runTest(dispatcher) {
        context = context.copy(animal = animal("20/07/2026"))   // 135 días hoy
        val model = model(); runCurrent()
        assertEquals(WeighingType.CONTROL, model.state.value.form.type)
        model.change(model.state.value.form.copy(date = "22/11/2026"))   // 125 días
        assertEquals(WeighingType.D120, model.state.value.suggested)
        assertEquals(WeighingType.D120, model.state.value.form.type)
        model.change(model.state.value.form.copy(type = WeighingType.EVALUATION))
        model.change(model.state.value.form.copy(date = "02/12/2026"))
        assertEquals(WeighingType.CONTROL, model.state.value.suggested)
        assertEquals(WeighingType.EVALUATION, model.state.value.form.type)
    }

    @Test fun doubleSaveSendsOnceWithSameId() = runTest(dispatcher) {
        val pending = CompletableDeferred<WeighingResult>()
        answer = { pending.await() }
        val model = model(); runCurrent()
        model.change(model.state.value.form.copy(type = WeighingType.CONTROL, weightKg = "30"))
        model.save(); model.save(); runCurrent()
        assertEquals(1, saved.size)
        assertTrue(model.state.value.saving)
        pending.complete(WeighingResult.SAVED_OFFLINE); runCurrent()
        assertEquals(WeighingResult.SAVED_OFFLINE, model.state.value.result)
        answer = { WeighingResult.SENT }
        val restored = model(); runCurrent()   // misma pantalla tras rotar: mismo SavedStateHandle
        assertEquals("30", restored.state.value.form.weightKg)
        restored.save(); runCurrent()
        assertEquals(saved[0].first, saved[1].first)
    }

    @Test fun errorKeepsWhatWasTyped() = runTest(dispatcher) {
        answer = { throw WeighingException("x") }
        val model = model(); runCurrent()
        model.change(model.state.value.form.copy(type = WeighingType.CONTROL, weightKg = "30"))
        model.save(); runCurrent()
        assertEquals("x", model.state.value.error)
        assertEquals("30", model.state.value.form.weightKg)
        assertFalse(model.state.value.saving)
        assertNull(model.state.value.result)
    }

    @Test fun invalidFormShowsFieldErrors() = runTest(dispatcher) {
        val model = model(); runCurrent()
        model.save(); runCurrent()
        assertTrue(WeighingField.WEIGHT in model.state.value.errors)
        assertTrue(saved.isEmpty())
    }

    @Test fun loadFailureShowsExplanation() = runTest(dispatcher) {
        val failing = object : WeighingRepository by repository {
            override suspend fun load(animalId: String): WeighingContext = throw WeighingException("No tienes permiso para registrar pesajes.", true)
        }
        val model = AnimalWeighingViewModel(failing, handle, { today }, dispatcher); runCurrent()
        assertEquals("No tienes permiso para registrar pesajes.", model.state.value.error)
        assertTrue(model.state.value.reloadRequired)
        model.save(); runCurrent()
        assertTrue(saved.isEmpty())
    }
}
