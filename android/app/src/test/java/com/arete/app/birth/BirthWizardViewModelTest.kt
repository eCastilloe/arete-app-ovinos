package com.arete.app.birth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.arete.app.birth.BirthFixtures.context
import com.arete.app.data.model.*
import com.arete.app.data.repository.BirthException
import com.arete.app.data.repository.BirthRepository
import com.arete.app.data.repository.SimulatedBirthRepository
import com.arete.app.ui.screens.birth.BirthWizardViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

/** HU-25: recorrido del asistente madre → fecha/semental → crías → foto → resumen. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthWizardViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val viewModels = ViewModelStore()
    private val saved = mutableListOf<Pair<String, BirthForm>>()
    private var today: LocalDate = BirthFixtures.today
    /** Lo que entrega RemoteBirthSource: madre y animales con permiso de lectura, y si puede capturar. */
    private var ranch: suspend () -> BirthContext = { context() }
    // El guardado simulado de HU-25, envuelto para ver qué recibe.
    private val repository = object : BirthRepository {
        private val simulated = SimulatedBirthRepository({ ranch() }, { today })
        override suspend fun loadBirth(motherId: String) = simulated.loadBirth(motherId)
        override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
            saved += birthId to form
            return simulated.save(context, birthId, form)
        }
    }
    private var photos = 0
    private var importPhoto: suspend (String) -> BirthPhoto = { BirthFixtures.photo.copy(path = "/fotos/parto-${++photos}.jpg") }
    private val discarded = mutableListOf<String>()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { viewModels.clear(); Dispatchers.resetMain() }

    private fun TestScope.model(handle: SavedStateHandle = SavedStateHandle(mapOf("animalId" to "m-101")), idle: Boolean = true) =
        BirthWizardViewModel(repository, handle, { today }, { importPhoto(it) }, dispatcher, { discarded += it })
            .also { viewModels.put("birth-${System.nanoTime()}", it); if (idle) advanceUntilIdle() }

    /** Lleva el asistente hasta el resumen con un parto válido. */
    private fun TestScope.atSummary(model: BirthWizardViewModel) {
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        repeat(4) { model.next() }
        assertEquals(BirthStep.SUMMARY, model.state.value.step)
    }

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
        assertEquals("La 55 está dada de baja (Muerta). Solo se registran partos de hembras activas.",
            model.state.value.errors[BirthField.MOTHER])
    }

    @Test fun futureDateStopsTheSecondStep() = runTest(dispatcher) {
        val model = model()
        model.next()
        model.changeDate("25/11/2026")
        model.next()
        assertEquals(BirthStep.DATE_AND_SIRE, model.state.value.step)
        assertEquals("La fecha del parto no puede ser futura.", model.state.value.errors[BirthField.DATE])
    }

    // RNF-04: la fecha sin teclearla.
    @Test fun todayAndYesterdayButtons() = runTest(dispatcher) {
        val model = model()
        model.pickDaysAgo(1)
        assertEquals("19/11/2026", model.state.value.form.date)
        model.pickDaysAgo(0)
        assertEquals("20/11/2026", model.state.value.form.date)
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

    // Revisión de #61: cada foto reemplazada, quitada o sin guardar se borra del celular.
    @Test fun replacedRemovedAndUnsavedPhotosAreDeleted() = runTest(dispatcher) {
        val model = model()
        model.attachPhoto("content://primera")
        advanceUntilIdle()
        model.attachPhoto("content://segunda")
        advanceUntilIdle()
        assertEquals(listOf("/fotos/parto-1.jpg"), discarded)
        model.removePhoto()
        assertEquals(listOf("/fotos/parto-1.jpg", "/fotos/parto-2.jpg"), discarded)
        model.attachPhoto("content://tercera")
        advanceUntilIdle()
        // Salir del asistente sin guardar (o con el guardado simulado) borra la última.
        viewModels.clear()
        assertEquals("/fotos/parto-3.jpg", discarded.last())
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

    // Revisión de #61: el guardado se intenta desde el RESUMEN. Si el mes cambió mientras se
    // capturaba (medianoche del día 30), la fecha ya quedó fuera de ventana y se regresa a ella.
    @Test fun saveFromTheSummaryWithAnErrorGoesBackToTheFirstStepWithIt() = runTest(dispatcher) {
        today = LocalDate.of(2026, 11, 30)
        val model = model()
        atSummary(model)
        today = LocalDate.of(2026, 12, 1)
        model.save()
        advanceUntilIdle()
        assertEquals(BirthStep.DATE_AND_SIRE, model.state.value.step)
        assertEquals("Fuera de la ventana de registro: solicita el alta a la Asociación.", model.state.value.errors[BirthField.DATE])
        assertEquals("Revisa los datos marcados.", model.state.value.error)
        assertTrue(saved.isEmpty())
    }

    @Test fun backAndEditFromTheSummaryOnlyGoToEarlierSteps() = runTest(dispatcher) {
        val model = model()
        model.back()
        assertEquals(BirthStep.MOTHER, model.state.value.step)
        atSummary(model)
        model.editStep(BirthStep.LAMBS)
        assertEquals(BirthStep.LAMBS, model.state.value.step)
        model.editStep(BirthStep.PHOTO)
        assertEquals(BirthStep.LAMBS, model.state.value.step)
        model.editStep(BirthStep.MOTHER)
        assertEquals(BirthStep.MOTHER, model.state.value.step)
    }

    // Revisión de #61: lo que de verdad regresa RemoteBirthSource para quien no tiene captura:
    // la madre y los animales (lectura) con canCapture = false.
    @Test fun userWithoutCaptureSeesTheMotherButCannotCapture() = runTest(dispatcher) {
        ranch = { context(canCapture = false) }
        val model = model()
        with(model.state.value) {
            assertNotNull(context)
            assertEquals("m-101", form.motherId)
            assertFalse(editable)
        }
        model.next()
        model.changeLambCount(3)
        model.attachPhoto("content://foto")
        advanceUntilIdle()
        assertEquals(BirthStep.MOTHER, model.state.value.step)
        assertEquals(1, model.state.value.form.lambs.size)
        assertNull(model.state.value.form.photo)
    }

    @Test fun animalOutsideTheActiveRanchShowsTheReason() = runTest(dispatcher) {
        ranch = { throw BirthException("No encontramos este animal en el rancho activo.") }
        val model = model()
        assertNull(model.state.value.context)
        assertEquals("No encontramos este animal en el rancho activo.", model.state.value.error)
    }

    @Test fun connectionErrorCanBeRetried() = runTest(dispatcher) {
        var fail = true
        ranch = { if (fail) throw IOException("sin red") else context() }
        val model = model()
        assertEquals("No pudimos consultar el rancho. Revisa tu conexión e intenta de nuevo.", model.state.value.error)
        fail = false
        model.load()
        advanceUntilIdle()
        assertNotNull(model.state.value.context)
    }

    // Si Android cierra la app (p. ej. al abrir la cámara), la captura, la foto y el paso se recuperan.
    @Test fun captureAndPhotoSurviveProcessRecreation() = runTest(dispatcher) {
        val handle = SavedStateHandle(mapOf("animalId" to "m-101"))
        val first = model(handle)
        first.attachPhoto("content://foto")
        advanceUntilIdle()
        first.next()
        first.next()
        first.changeLambCount(3)
        val id = handle.get<String>("birthId")
        val second = model(handle)
        assertEquals(BirthStep.LAMBS, second.state.value.step)
        assertEquals(3, second.state.value.form.lambs.size)
        assertEquals(first.state.value.form.photo, second.state.value.form.photo)
        assertEquals(id, handle.get<String>("birthId"))
    }

    // Revisión de #61: la cámara regresa mientras el proceso recreado todavía consulta el rancho.
    @Test fun cameraResultArrivingBeforeLoadIsAttachedWhenLoadFinishes() = runTest(dispatcher) {
        val loaded = CompletableDeferred<BirthContext>()
        ranch = { loaded.await() }
        val handle = SavedStateHandle(mapOf("animalId" to "m-101"))
        val model = model(handle, idle = false)
        runCurrent()
        assertTrue(model.state.value.loading)
        model.attachPhoto("content://camara")
        assertEquals("content://camara", handle.get<String>("birthPendingPhoto"))

        loaded.complete(context())
        advanceUntilIdle()
        assertEquals("/fotos/parto-1.jpg", model.state.value.form.photo?.path)
        assertNull(handle.get<String>("birthPendingPhoto"))
    }

    @Test fun simulatedRepositoryRejectsInvalidDataAndUsersWithoutCapture() = runTest(dispatcher) {
        val simulated = SimulatedBirthRepository({ ranch() }, { today })
        assertThrows(BirthException::class.java) { kotlinx.coroutines.runBlocking { simulated.save(context(false), "p1", BirthFixtures.validForm()) } }
        assertThrows(BirthException::class.java) {
            kotlinx.coroutines.runBlocking { simulated.save(context(), "p1", BirthFixtures.validForm().copy(photo = null)) }
        }
    }
}
