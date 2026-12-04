package com.arete.app.animal

import androidx.lifecycle.SavedStateHandle
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.animal.AnimalWeaningViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class AnimalWeaningViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val today = LocalDate.of(2026, 12, 3)
    private val context = WeaningContext(AnimalRecord("cria", "rancho", AnimalForm(folio = "C-35",
        sex = AnimalSex.FEMALE, category = AnimalCategory.SUCKLING, birthDate = "01/09/2026")), "Rancho", "sesion")
    private val handle = SavedStateHandle(mapOf("animalId" to "cria"))
    private val savedIds = mutableListOf<String>()
    private var failure: WeaningException? = null
    private var result = WeaningResult.SENT_MOTHER_MAINTENANCE
    private val repo = object : WeaningRepository {
        override suspend fun load(animalId: String): WeaningContext { assertEquals("cria", animalId); return context }
        override suspend fun save(context: WeaningContext, id: String, form: WeaningForm): WeaningResult {
            savedIds += id
            delay(10)
            failure?.let { throw it }
            return result
        }
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun finish() { Dispatchers.resetMain() }
    private fun model() = AnimalWeaningViewModel(repo, handle, { today }, dispatcher)
    private fun valid() = WeaningForm(WeaningDestination.FATTENING, "18,5", "03/12/2026")

    @Test fun invalidFieldsStayVisibleAndAreNeverSent() = runTest(dispatcher) {
        val model = model(); advanceUntilIdle()
        model.change(valid().copy(weightKg = "0", destination = null))
        model.save(); advanceUntilIdle()
        assertEquals(setOf(WeaningField.WEIGHT, WeaningField.DESTINATION), model.state.value.errors.keys)
        assertTrue(savedIds.isEmpty())
    }

    @Test fun repeatedTapsSaveOnceAndExposeTheMotherResult() = runTest(dispatcher) {
        val model = model(); advanceUntilIdle()
        model.change(valid()); model.save(); model.save()
        advanceUntilIdle()
        assertEquals(1, savedIds.size)
        assertEquals(WeaningResult.SENT_MOTHER_MAINTENANCE, model.state.value.result)
        model.save(); advanceUntilIdle()
        assertEquals(1, savedIds.size)
    }

    @Test fun editableRejectionPreservesFormAndSameIdAcrossRecreation() = runTest(dispatcher) {
        val model = model(); advanceUntilIdle()
        model.change(valid())
        failure = WeaningException("Revisa los datos.")
        model.save(); advanceUntilIdle()
        assertEquals(valid(), model.state.value.form)
        assertNull(model.state.value.result)
        val reopened = model(); advanceUntilIdle()
        assertEquals(valid(), reopened.state.value.form)
        failure = null
        reopened.save(); advanceUntilIdle()
        assertEquals(2, savedIds.size)
        assertEquals(savedIds[0], savedIds[1])
    }

    @Test fun unconfirmedRequestCannotBeRepeatedUntilReload() = runTest(dispatcher) {
        val model = model(); advanceUntilIdle()
        model.change(valid())
        failure = WeaningException("Actualiza la ficha.", true)
        model.save(); advanceUntilIdle()
        model.save(); advanceUntilIdle()
        assertEquals(1, savedIds.size)
        assertTrue(model.state.value.reloadRequired)
        assertEquals(valid(), model.state.value.form)
    }

    @Test fun offlineResultIsDistinctFromServerConfirmation() = runTest(dispatcher) {
        result = WeaningResult.SAVED_OFFLINE
        val model = model(); advanceUntilIdle()
        model.change(valid()); model.save(); advanceUntilIdle()
        assertEquals(WeaningResult.SAVED_OFFLINE, model.state.value.result)
    }
}
