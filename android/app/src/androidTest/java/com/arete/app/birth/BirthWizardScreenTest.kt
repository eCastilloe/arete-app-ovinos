package com.arete.app.birth

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.arete.app.data.model.*
import com.arete.app.data.repository.SimulatedBirthRepository
import com.arete.app.ui.screens.animal.AnimalDetailContent
import com.arete.app.ui.screens.animal.AnimalDetailState
import com.arete.app.ui.screens.birth.BirthWizardActions
import com.arete.app.ui.screens.birth.BirthWizardContent
import com.arete.app.ui.screens.birth.BirthWizardState
import com.arete.app.ui.screens.birth.BirthWizardViewModel
import com.arete.app.ui.theme.AreteTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** HU-25: asistente de parto en pantalla (CA-06.3, CA-06.5, CA-06.6, candado y tamaños de campo). */
class BirthWizardScreenTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private val today = LocalDate.of(2026, 11, 20)
    private val ranch = "rancho-1"

    private fun animal(id: String, folio: String, sex: AnimalSex, situation: AnimalSituation = AnimalSituation.ACTIVE) =
        AnimalRecord(id, ranch, AnimalForm(folio = folio, sex = sex, birthDate = "10/01/2023", breed = "Dorper",
            category = if (sex == AnimalSex.FEMALE) AnimalCategory.EWE else AnimalCategory.STUD), situation = situation)

    private val mother = animal("m-101", "101", AnimalSex.FEMALE)
    private val stud = animal("m-287", "287", AnimalSex.MALE)
    private val records = listOf(mother, stud, animal("m-55", "55", AnimalSex.FEMALE, AnimalSituation.DEAD))
    private val context = BirthContext(ranch, "Rancho de prueba", true, mother, records, simulatedSave = true)
    private val photo = BirthPhoto("/no-existe/parto.jpg", 312_000, "a".repeat(64))
    private val fiveLambs = List(5) { LambDraft(alive = it != 1) }

    @After fun cleanup() { compose.runOnIdle { store.clear() } }

    private fun show(state: BirthWizardState, actions: BirthWizardActions = BirthWizardActions()) =
        compose.setContent { AreteTheme { BirthWizardContent(state, actions) } }

    private fun ready(step: BirthStep, form: BirthForm = BirthForm(mother.id, "101", "18/11/2026")) =
        BirthWizardState(loading = false, context = context, form = form, step = step)

    // CA-06.3
    @Test fun withoutPhotoNextAndSaveAreDisabled() {
        show(ready(BirthStep.PHOTO))
        compose.onNodeWithTag("birth-step").assertTextEquals("Paso 4 de 5 · Foto")
        compose.onNodeWithTag("birth-simulated").assertIsDisplayed()
        compose.onNodeWithTag("birth-next").assertIsNotEnabled().assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("birth-photo-camera").performScrollTo().assertIsEnabled().assertHeightIsAtLeast(56.dp)
    }

    @Test fun summaryWithoutPhotoCannotBeSaved() {
        show(ready(BirthStep.SUMMARY))
        compose.onNodeWithTag("birth-save").assertIsNotEnabled()
    }

    // El resumen advierte el candado antes de confirmar; CA-06.6 cuenta las crías vivas.
    @Test fun summaryWarnsAboutTheLockAndCountsLiveLambs() {
        var saves = 0
        show(ready(BirthStep.SUMMARY, BirthForm(mother.id, "101", "18/11/2026", stud.id, ConceptionMethod.INSEMINATION,
            fiveLambs, photo)), BirthWizardActions(onSave = { saves++ }))
        compose.onNodeWithTag("birth-summary-lock").performScrollTo()
            .assert(hasAnyDescendant(hasText("Una vez guardado no podrás modificarlo")))
        compose.onNodeWithTag("birth-summary-live").assertTextEquals("4 crías vivas — elegibles para arete SINIIGA")
        compose.onNodeWithTag("birth-summary-type").assert(hasAnyDescendant(hasText("Quíntuple · 5 crías")))
        compose.onNodeWithTag("birth-summary-sire").assert(hasAnyDescendant(hasText("287")))
        compose.onNodeWithTag("birth-save").assertTextEquals("Guardar parto de 5 crías").assertIsEnabled().performClick()
        assertEquals(1, saves)
    }

    // CA-06.5
    @Test fun maleMotherShowsTheMessageNextToTheField() {
        show(ready(BirthStep.MOTHER, BirthForm(stud.id, "287", "18/11/2026")).copy(
            errors = mapOf(BirthField.MOTHER to "El 287 es macho. La madre debe ser una hembra.")))
        compose.onNodeWithTag("birth-mother-folio-error", useUnmergedTree = true)
            .assertTextEquals("El 287 es macho. La madre debe ser una hembra.")
        compose.onNodeWithTag("birth-mother-card").assert(hasAnyDescendant(hasText("♂ Macho · Activo · Dorper")))
    }

    @Test fun outsideTheMonthExplainsHowToAskTheAssociation() {
        show(ready(BirthStep.DATE_AND_SIRE).copy(errors = mapOf(BirthField.DATE to "Fuera de la ventana de registro: solicita el alta a la Asociación.")))
        compose.onNodeWithTag("birth-window-help").performScrollTo().assertIsDisplayed()
    }

    @Test fun lambCounterShowsBirthTypeAndKeepsLimits() {
        val counts = mutableListOf<Int>()
        show(ready(BirthStep.LAMBS, BirthForm(mother.id, "101", "18/11/2026", lambs = List(2) { LambDraft() })),
            BirthWizardActions(onLambCount = { counts += it }))
        compose.onNodeWithTag("birth-type").assertTextEquals("Parto gemelar")
        compose.onNodeWithTag("birth-lamb-plus").assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("birth-lamb-minus").performClick()
        assertEquals(listOf(3, 1), counts)
        compose.onNodeWithTag("birth-lamb-1-alive").performScrollTo().assertHeightIsAtLeast(56.dp)
        // CA-N04.3: el rosa y el azul llevan texto.
        compose.onNodeWithTag("birth-lamb-0-female").assert(hasText("♀ Hembra"))
        compose.onNodeWithTag("birth-lamb-0-male").assert(hasText("♂ Macho"))
    }

    @Test fun readOnlyUserSeesNoCaptureButtons() {
        show(BirthWizardState(loading = false, context = context.copy(canCapture = false)))
        compose.onNodeWithTag("birth-read-only").assertIsDisplayed()
        compose.onNodeWithTag("birth-next").assertDoesNotExist()
        compose.onNodeWithTag("birth-exit").assertIsDisplayed()
    }

    // Recorrido con el ViewModel y el guardado simulado de HU-25.
    @Test fun completeFlowWithSimulatedSave() {
        lateinit var model: BirthWizardViewModel
        var done = 0
        compose.runOnUiThread {
            model = BirthWizardViewModel(SimulatedBirthRepository({ context }, { today }), SavedStateHandle(mapOf("animalId" to mother.id)), { today }, { photo }, Dispatchers.Main)
            store.put("birth", model)
        }
        compose.setContent {
            val state by model.state.collectAsState()
            AreteTheme { BirthWizardContent(state, BirthWizardActions(onDate = model::changeDate, onSire = model::changeSire,
                onLambCount = model::changeLambCount, onLamb = model::changeLamb, onCamera = { model.attachPhoto("content://foto") },
                onNext = model::next, onBack = model::back, onSave = model::save, onDone = { done++ })) }
        }
        compose.waitUntil(10_000) { model.state.value.context != null }
        compose.onNodeWithTag("birth-next").performClick()
        compose.onNodeWithTag("birth-sire-m-287").performScrollTo().performClick()
        compose.onNodeWithTag("birth-next").performClick()
        compose.onNodeWithTag("birth-lamb-plus").performClick()
        compose.onNodeWithTag("birth-lamb-1-weight").performScrollTo().performTextReplacement("3,4")
        compose.onNodeWithTag("birth-next").performClick()
        compose.onNodeWithTag("birth-photo-camera").performScrollTo().performClick()
        compose.waitUntil(10_000) { model.state.value.form.photo != null }
        compose.onNodeWithTag("birth-next").performClick()
        compose.onNodeWithTag("birth-save").assertTextEquals("Guardar parto de 2 crías").performClick()
        compose.waitUntil(10_000) { model.state.value.receipt != null }
        compose.onNodeWithTag("birth-receipt-ok").performClick()
        assertEquals(1, done)
    }

    // HU-26: el diálogo final dice si quedó bloqueado en el servidor, en el celular o con la foto por subir.
    @Test fun receiptExplainsWhereTheBirthWasSaved() {
        var state by androidx.compose.runtime.mutableStateOf(ready(BirthStep.SUMMARY).copy(
            receipt = BirthReceipt("p1", "101", "Gemelar", 2, 2, lambFolios = listOf("101-261118-1", "101-261118-2"))))
        compose.setContent { AreteTheme { BirthWizardContent(state, BirthWizardActions()) } }
        compose.onNodeWithTag("birth-receipt-title").assertTextEquals("Parto guardado y bloqueado")
        compose.onNodeWithTag("birth-receipt-folios").assertTextEquals("Crías en el inventario: 101-261118-1, 101-261118-2")
        compose.onNodeWithTag("birth-receipt-photo-pending").assertDoesNotExist()
        state = state.copy(receipt = state.receipt!!.copy(photoPending = true))
        compose.onNodeWithTag("birth-receipt-photo-pending").assertIsDisplayed()
        state = state.copy(receipt = BirthReceipt("p1", "101", "Gemelar", 2, 2, queued = true, photoPending = true))
        compose.onNodeWithTag("birth-receipt-title").assertTextEquals("Guardado en el celular")
        compose.onNodeWithTag("birth-receipt-queued").assertIsDisplayed()
        compose.onNodeWithTag("birth-receipt-ok").assertHeightIsAtLeast(56.dp)
    }

    // Docs/05 pantalla 03: "Registrar parto" en la ficha de una hembra activa con permiso de CAPTURA (HU-12).
    @Test fun detailOffersBirthOnlyToActiveFemalesWithCapture() {
        var opened: String? = null
        fun detail(animal: AnimalRecord, capture: Boolean, edit: Boolean) = AnimalDetailState(false,
            AnimalDetail(animal, "Rancho de prueba", "Desconocida", "Desconocido", edit, false, canCapture = capture), onDate = today)
        // Encargado con captura y sin edición: sí ve el botón.
        var state by androidx.compose.runtime.mutableStateOf(detail(mother, capture = true, edit = false))
        compose.setContent { AreteTheme { AnimalDetailContent(state, {}, {}, {}, {}, onBirth = { opened = it }) } }
        compose.onNodeWithTag("detail-birth").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(mother.id, opened)
        compose.onNodeWithTag("detail-edit").assertDoesNotExist()
        // Con edición pero sin captura no lo ve (el servidor respondería 403); tampoco en un macho o una baja.
        listOf(detail(mother, capture = false, edit = true), detail(stud, capture = true, edit = true),
            detail(records[2], capture = true, edit = true)).forEach {
            state = it
            compose.onNodeWithTag("detail-birth").assertDoesNotExist()
        }
    }

    // Revisión de #61: tocar fuera del diálogo y el botón no regresan dos pantallas.
    @Test fun receiptClosesOnlyOnce() {
        var done = 0
        show(ready(BirthStep.SUMMARY).copy(receipt = BirthReceipt("p1", "101", "Simple", 1, 1, simulated = true)),
            BirthWizardActions(onDone = { done++ }))
        compose.onNodeWithTag("birth-receipt-ok").performClick()
        compose.onNodeWithTag("birth-receipt-ok").performClick()
        compose.runOnIdle { assertEquals(1, done) }
    }

    @Test fun todayAndYesterdayButtonsAreLargeEnough() {
        val picked = mutableListOf<Int>()
        show(ready(BirthStep.DATE_AND_SIRE), BirthWizardActions(onDaysAgo = { picked += it }))
        compose.onNodeWithTag("birth-date-today").assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("birth-date-yesterday").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf(0, 1), picked)
    }
}
