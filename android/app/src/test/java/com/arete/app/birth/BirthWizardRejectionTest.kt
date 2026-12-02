package com.arete.app.birth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.arete.app.birth.BirthFixtures.context
import com.arete.app.birth.BirthFixtures.today
import com.arete.app.data.model.*
import com.arete.app.data.repository.BirthException
import com.arete.app.data.repository.BirthRepository
import com.arete.app.ui.screens.birth.BirthWizardViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** HU-26: lo que rechaza el servidor regresa al paso y al campo que hay que corregir. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthWizardRejectionTest {
    private val dispatcher = StandardTestDispatcher()
    private var failure: Exception? = null
    private var saves = 0
    private val repository = object : BirthRepository {
        override suspend fun loadBirth(motherId: String) = context()
        override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
            saves++
            failure?.let { throw it }
            return BirthReceipt(birthId, "101", "Gemelar", 2, 2, lambFolios = listOf("101-261118-1", "101-261118-2"))
        }
    }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun TestScope.readyToSave(): BirthWizardViewModel {
        val model = BirthWizardViewModel(repository, SavedStateHandle(mapOf("animalId" to "m-101")), { today },
            { BirthFixtures.photo }, dispatcher)
        advanceUntilIdle()
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        repeat(4) { model.next() }
        assertEquals(BirthStep.SUMMARY, model.state.value.step)
        return model
    }

    @Test fun outsideWindowReturnsToTheDateWithTheMessage() = runTest(dispatcher) {
        failure = BirthException("Fuera de la ventana de registro: solicita el alta a la Asociación.", BirthField.DATE)
        val model = readyToSave()
        model.save()
        advanceUntilIdle()
        with(model.state.value) {
            assertEquals(BirthStep.DATE_AND_SIRE, step)
            assertEquals("Fuera de la ventana de registro: solicita el alta a la Asociación.", errors[BirthField.DATE])
            assertNull(receipt)
            assertTrue(canSave)        // se corrige y se vuelve a intentar con el mismo id
        }
    }

    @Test fun rejectionThatNeedsReopeningBlocksAnotherSave() = runTest(dispatcher) {
        failure = BirthException("Tu sesión terminó. Vuelve a entrar.", reloadRequired = true)
        val model = readyToSave()
        model.save()
        advanceUntilIdle()
        assertEquals("Tu sesión terminó. Vuelve a entrar.", model.state.value.error)
        assertFalse(model.state.value.canSave)
        model.save()
        advanceUntilIdle()
        assertEquals(1, saves)
    }

    // Si se intentó guardar en la API y no se sabe si llegó, la foto se conserva para poder subirla.
    @Test fun photoIsKeptWhenTheServerResultIsUncertain() = runTest(dispatcher) {
        failure = BirthException("No pudimos confirmar si el parto se guardó.", reloadRequired = true)
        val discarded = mutableListOf<String>()
        val store = ViewModelStore()
        val model = BirthWizardViewModel(repository, SavedStateHandle(mapOf("animalId" to "m-101")), { today },
            { BirthFixtures.photo }, dispatcher, { discarded += it })
        store.put("birth", model)
        advanceUntilIdle()
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        repeat(4) { model.next() }
        model.save()
        advanceUntilIdle()
        store.clear()
        assertTrue(discarded.isEmpty())
    }

    @Test fun savedBirthShowsServerFolios() = runTest(dispatcher) {
        val model = readyToSave()
        model.save()
        advanceUntilIdle()
        assertEquals(listOf("101-261118-1", "101-261118-2"), model.state.value.receipt?.lambFolios)
        assertFalse(model.state.value.receipt!!.simulated)
    }
}
