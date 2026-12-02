package com.arete.app.birth

import androidx.lifecycle.SavedStateHandle
import com.arete.app.birth.BirthFixtures.context
import com.arete.app.birth.BirthFixtures.today
import com.arete.app.data.model.*
import com.arete.app.data.repository.BirthException
import com.arete.app.data.repository.BirthRepository
import com.arete.app.data.repository.SimulatedBirthRepository
import com.arete.app.ui.screens.birth.BirthWizardViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** HU-25: recorrido del asistente madre → fecha/semental → crías → foto → resumen. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthWizardViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val saved = mutableListOf<Pair<String, BirthForm>>()
    private var ranch: () -> AnimalEditorContext = {
        AnimalEditorContext(BirthFixtures.RANCH, "Rancho de prueba", true, context().records, existing = BirthFixtures.mother)
    }
    // El guardado simulado de HU-25, envuelto para ver qué recibe.
    private val repository = object : BirthRepository {
        private val simulated = SimulatedBirthRepository({ ranch() }, { today })
        override suspend fun loadBirth(motherId: String) = simulated.loadBirth(motherId)
        override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
            saved += birthId to form
            return simulated.save(context, birthId, form)
        }
    }
    private var importPhoto: suspend (String) -> BirthPhoto = { BirthFixtures.photo }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun TestScope.model(handle: SavedStateHandle = SavedStateHandle(mapOf("animalId" to "m-101"))) =
        BirthWizardViewModel(repository, handle, { today }, { importPhoto(it) }, dispatcher).also { advanceUntilIdle() }

    @Test fun startsWithTheMotherOfTheFichaAndToday() = runTest(dispatcher) {
        val state = model().state.value
        assertFalse(state.loading)
        assertEquals(BirthStep.MOTHER, state.step)
        assertEquals("m-101", state.form.motherId)
        assertEquals("101", state.form.motherFolio)
        assertEquals("20/11/2026", state.form.date)
        assertEquals(1, state.form.lambs.size)
        assertTrue(state.context!!.simulatedSave)
    }

    // CA-06.5
    @Test fun maleTypedAsMotherStopsTheFirstStepWithAClearMessage() = runTest(dispatcher) {
        val model = model()
        model.changeMotherFolio("287")
        model.next()
        assertEquals(BirthStep.MOTHER, model.state.value.step)
        assertEquals("El 287 es macho. La madre debe ser una hembra.", model.state.value.errors[BirthField.MOTHER])
        model.changeMotherFolio("55")
        model.next()
        assertTrue(model.state.value.errors.getValue(BirthField.MOTHER).contains("dada de baja"))
    }

    @Test fun futureDateStopsTheSecondStep() = runTest(dispatcher) {
        val model = model()
        model.next()
        model.changeDate("25/11/2026")
        model.next()
        assertEquals(BirthStep.DATE_AND_SIRE, model.state.value.step)
        assertEquals("La fecha del parto no puede ser futura.", model.state.value.errors[BirthField.DATE])
    }

    @Test fun lambCounterStaysBetweenOneAndFive() = runTest(dispatcher) {
        val model = model()
        model.changeLambCount(0)
        assertEquals(1, model.state.value.form.lambs.size)
        model.changeLamb(0, LambDraft(AnimalSex.MALE, "3.4", "Café", alive = false))
        repeat(7) { model.changeLambCount(model.state.value.form.lambs.size + 1) }
        assertEquals(MAX_LAMBS, model.state.value.form.lambs.size)
        model.changeLambCount(2)
        // Al bajar se conservan las primeras crías tal como se capturaron.
        assertEquals(listOf(LambDraft(AnimalSex.MALE, "3.4", "Café", alive = false), LambDraft()), model.state.value.form.lambs)
    }

    // CA-06.3: sin foto no se puede avanzar ni guardar.
    @Test fun photoStepAndSaveNeedAPhoto() = runTest(dispatcher) {
        val model = model()
        repeat(3) { model.next() }
        assertEquals(BirthStep.PHOTO, model.state.value.step)
        assertFalse(model.state.value.canSave)
        model.next()
        assertEquals(BirthStep.PHOTO, model.state.value.step)
        assertEquals("Toma la foto de las crías con la madre.", model.state.value.errors[BirthField.PHOTO])
        model.save()
        advanceUntilIdle()
        assertTrue(saved.isEmpty())

        model.attachPhoto("content://foto")
        advanceUntilIdle()
        assertTrue(model.state.value.canSave)
        model.next()
        assertEquals(BirthStep.SUMMARY, model.state.value.step)
    }

    @Test fun photoThatCannotBeCompressedShowsTheReason() = runTest(dispatcher) {
        importPhoto = { throw IOException("No pudimos reducir la foto a 500 KB. Toma otra foto con mejor luz.") }
        val model = model()
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        assertNull(model.state.value.form.photo)
        assertFalse(model.state.value.photoBusy)
        assertEquals("No pudimos reducir la foto a 500 KB. Toma otra foto con mejor luz.", model.state.value.error)
    }

    @Test fun completeFlowSavesTwinsWithOneIdAndShowsTheSummary() = runTest(dispatcher) {
        val model = model()
        model.next()
        model.changeSire(BirthFixtures.male.id)
        model.changeMethod(ConceptionMethod.NATURAL)
        model.next()
        model.changeLambCount(2)
        model.changeLamb(1, LambDraft(AnimalSex.MALE, "3,1", alive = false))
        model.next()
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        model.next()
        assertEquals(BirthStep.SUMMARY, model.state.value.step)
        model.save()
        advanceUntilIdle()

        val receipt = requireNotNull(model.state.value.receipt)
        assertEquals("Gemelar", receipt.birthType)
        assertEquals(2, receipt.bornCount)
        assertEquals(1, receipt.liveCount)
        assertTrue(receipt.simulated)
        assertEquals(1, saved.size)
        assertEquals(receipt.id, saved.single().first)
        assertEquals(BirthFixtures.male.id, saved.single().second.sireId)
        // Ya guardado, el asistente no acepta cambios ni un segundo guardado.
        model.changeLambCount(3)
        model.save()
        advanceUntilIdle()
        assertEquals(2, model.state.value.form.lambs.size)
        assertEquals(1, saved.size)
    }

    @Test fun saveWithAnErrorGoesBackToTheFirstStepWithIt() = runTest(dispatcher) {
        val model = model()
        repeat(2) { model.next() }
        model.changeLamb(0, LambDraft(weightKg = "40"))
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        // Desde el resumen se regresa a corregir la fecha; luego se intenta guardar con un peso inválido.
        model.changeDate("01/10/2026")
        model.save()
        advanceUntilIdle()
        assertEquals(BirthStep.DATE_AND_SIRE, model.state.value.step)
        assertEquals("Fuera de la ventana de registro: solicita el alta a la Asociación.", model.state.value.errors[BirthField.DATE])
        assertNotNull(model.state.value.errors[BirthField.lambWeight(0)])
        assertTrue(saved.isEmpty())
    }

    @Test fun backAndEditFromTheSummaryOnlyGoToEarlierSteps() = runTest(dispatcher) {
        val model = model()
        model.back()
        assertEquals(BirthStep.MOTHER, model.state.value.step)
        model.next()
        model.next()
        model.editStep(BirthStep.PHOTO)
        assertEquals(BirthStep.LAMBS, model.state.value.step)
        model.editStep(BirthStep.MOTHER)
        assertEquals(BirthStep.MOTHER, model.state.value.step)
    }

    @Test fun readOnlyUserCannotCapture() = runTest(dispatcher) {
        ranch = { AnimalEditorContext(BirthFixtures.RANCH, "Rancho de prueba", false, context().records, existing = BirthFixtures.mother) }
        val model = model()
        assertFalse(model.state.value.editable)
        model.next()
        model.changeLambCount(3)
        assertEquals(BirthStep.MOTHER, model.state.value.step)
        assertEquals(1, model.state.value.form.lambs.size)
    }

    @Test fun animalOfAnotherRanchIsNotOffered() = runTest(dispatcher) {
        ranch = { AnimalEditorContext("otro", "Otro", true, emptyList(), existing = BirthFixtures.mother) }
        val model = model()
        assertNull(model.state.value.context)
        assertEquals("No encontramos este animal en el rancho activo.", model.state.value.error)
    }

    @Test fun connectionErrorCanBeRetried() = runTest(dispatcher) {
        var fail = true
        ranch = { if (fail) throw IOException("sin red") else
            AnimalEditorContext(BirthFixtures.RANCH, "Rancho de prueba", true, context().records, existing = BirthFixtures.mother) }
        val model = model()
        assertEquals("No pudimos consultar el rancho. Revisa tu conexión e intenta de nuevo.", model.state.value.error)
        fail = false
        model.load()
        advanceUntilIdle()
        assertNotNull(model.state.value.context)
    }

    // Si Android cierra la app (p. ej. al abrir la cámara), la captura y el paso se recuperan.
    @Test fun captureSurvivesProcessRecreation() = runTest(dispatcher) {
        val handle = SavedStateHandle(mapOf("animalId" to "m-101"))
        val first = model(handle)
        first.next()
        first.next()
        first.changeLambCount(3)
        val id = handle.get<String>("birthId")
        val second = model(handle)
        assertEquals(BirthStep.LAMBS, second.state.value.step)
        assertEquals(3, second.state.value.form.lambs.size)
        assertEquals(id, handle.get<String>("birthId"))
    }

    @Test fun simulatedRepositoryRejectsInvalidDataAndReadOnly() = runTest(dispatcher) {
        val simulated = SimulatedBirthRepository({ ranch() }, { today })
        assertThrows(BirthException::class.java) { kotlinx.coroutines.runBlocking { simulated.save(context(false), "p1", BirthFixtures.validForm()) } }
        assertThrows(BirthException::class.java) {
            kotlinx.coroutines.runBlocking { simulated.save(context(), "p1", BirthFixtures.validForm().copy(photo = null)) }
        }
    }
}
