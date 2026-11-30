package com.arete.app.animal

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.animal.*
import com.arete.app.ui.theme.AreteTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class AnimalDischargeScreenTest {
    @get:Rule val compose = createComposeRule()
    private val android = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(android.cacheDir, "hu22-${UUID.randomUUID()}.json")
    private val repo = DemoAnimalRepository(file, { true })
    private val store = ViewModelStore()
    private lateinit var model: AnimalDischargeViewModel
    private var backs = 0

    @After fun cleanup() { compose.runOnIdle { store.clear() }; file.delete() }
    private fun open(repository: AnimalDischargeRepository = repo, scale: Float = 1f, saved: SavedStateHandle = SavedStateHandle(mapOf("animalId" to "animal-0"))) {
        compose.runOnUiThread { model = AnimalDischargeViewModel(repository, saved); store.put("discharge", model) }
        compose.setContent {
            val state by model.state.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                AreteTheme { AnimalDischargeContent(state, model::change, model::requestConfirmation, model::confirm,
                    model::dismissConfirmation, model::load, { backs++ }) }
            }
        }
        compose.waitUntil(10_000) { !model.state.value.loading }
    }
    private fun input(key: String, text: String) { compose.onNodeWithTag("discharge-$key").performScrollTo().performTextReplacement(text) }
    private fun review() { compose.onNodeWithTag("discharge-review").performScrollTo().assertHeightIsAtLeast(56.dp).performClick() }
    private fun evidence(name: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(500, 5000)
        SystemClock.sleep(300)
        val bitmap = automation.takeScreenshot()
        val folder = File(android.getExternalFilesDir(null), "hu22-evidence").also { it.mkdirs() }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun deathValidatesKeyboardCancellationAndConfirmedLogicalDischarge() {
        val before = runBlocking { repo.loadDischarge("animal-0") }
        open()
        compose.onNodeWithTag("discharge-type-DEATH").assertHeightIsAtLeast(56.dp).performClick()
        input("date", "31/02/2026"); review()
        assertTrue("date" in model.state.value.errors)
        assertTrue("cause" in model.state.value.errors)
        input("date", "28/11/2026"); input("cause", "Prueba local de muerte")
        compose.onNodeWithTag("discharge-cause").performImeAction()
        compose.onNodeWithTag("discharge-cause").assertIsNotFocused()
        review()
        compose.onNodeWithText("El animal saldrá del inventario activo. Su ficha, pesajes e historial se conservan y podrás consultarlos en Bajas.").assertIsDisplayed()
        evidence("confirmacion-baja")
        compose.onNodeWithText("Cancelar").performClick()
        assertEquals(AnimalSituation.ACTIVE, runBlocking { repo.loadDischarge("animal-0") }.animal.situation)
        review(); compose.onNodeWithTag("discharge-confirm").performClick()
        compose.waitUntil(10_000) { model.state.value.saved }
        val after = runBlocking { repo.loadDischarge("animal-0") }
        assertEquals(AnimalSituation.DEAD, after.animal.situation)
        assertEquals(before.animal.form, after.animal.form)
        assertEquals(before.animal.lastWeightKg, after.animal.lastWeightKg)
    }
    @Test fun queryOnlyAndAlreadyDischargedDetailHideAction() {
        // La acción vive en la ficha completa de HU-20.
        val context = runBlocking { repo.loadDischarge("animal-0") }
        fun detailState(animal: AnimalRecord, canEdit: Boolean) = AnimalDetailState(loading = false,
            detail = AnimalDetail(animal, context.ranchName, "Desconocida", "Desconocido", canEdit, true))
        var state by mutableStateOf(detailState(context.animal, canEdit = false))
        compose.setContent { AreteTheme { AnimalDetailContent(state, {}, {}, {}, {}, onDischarge = {}) } }
        compose.onNodeWithTag("open-discharge").assertDoesNotExist()
        compose.runOnIdle { state = detailState(context.animal.copy(situation = AnimalSituation.SOLD), canEdit = true) }
        compose.onNodeWithTag("open-discharge").assertDoesNotExist()
        compose.runOnIdle { state = detailState(context.animal, canEdit = true) }
        compose.onNodeWithTag("open-discharge").performScrollTo().assertHeightIsAtLeast(56.dp).assertExists()
    }
    @Test fun directRouteWithoutPermissionHasNoSaveControl() {
        open(DemoAnimalRepository(file, { true }, { false }))
        compose.onNodeWithText("Solo tienes permiso de consulta.").assertIsDisplayed()
        compose.onNodeWithTag("discharge-review").assertDoesNotExist()
        compose.onNodeWithText("Volver a la ficha").performClick()
        assertEquals(1, backs)
    }
    @Test fun ambiguousFailureRetainsDraftAndRequiresReloadBeforeAnyRetry() {
        var writes = 0
        val wrapper = object : AnimalDischargeRepository {
            override suspend fun loadDischarge(animalId: String) = repo.loadDischarge(animalId)
            override suspend fun discharge(context: DischargeContext, discharge: AnimalDischarge) {
                writes++
                repo.discharge(context, discharge)
                throw DischargeException("No pudimos confirmar el resultado. Actualiza la ficha.", true)
            }
        }
        open(wrapper)
        compose.onNodeWithTag("discharge-type-SALE").performClick()
        input("notes", "No perder esta observación"); review()
        compose.onNodeWithTag("discharge-confirm").performClick()
        compose.waitUntil(10_000) { model.state.value.reloadRequired }
        compose.onNodeWithTag("discharge-review").assertIsNotEnabled()
        assertEquals("No perder esta observación", model.state.value.form.notes)
        assertFalse(model.state.value.saved)
        compose.onNodeWithText("Actualizar ficha").performScrollTo().performClick()
        compose.waitUntil(10_000) { !model.state.value.loading && model.state.value.context?.animal?.situation == AnimalSituation.SOLD }
        compose.onNodeWithTag("discharge-review").assertDoesNotExist()
        assertEquals(1, writes)
    }
    @Test fun repeatedConfirmationWhileSendingWritesOnce() {
        val release = CompletableDeferred<Unit>()
        var writes = 0
        val wrapper = object : AnimalDischargeRepository {
            override suspend fun loadDischarge(animalId: String) = repo.loadDischarge(animalId)
            override suspend fun discharge(context: DischargeContext, discharge: AnimalDischarge) { writes++; release.await(); repo.discharge(context, discharge) }
        }
        open(wrapper)
        compose.onNodeWithTag("discharge-type-CULL").performClick(); review()
        compose.onNodeWithTag("discharge-confirm").performClick()
        compose.runOnIdle { repeat(3) { model.confirm(); model.requestConfirmation() } }
        compose.onNodeWithTag("discharge-review").assertIsNotEnabled()
        release.complete(Unit)
        compose.waitUntil(10_000) { model.state.value.saved }
        assertEquals(1, writes)
    }
    @Test fun largeTextScrollsAndRestoredDraftKeepsUserInput() {
        open(scale = 1.5f, saved = SavedStateHandle(mapOf("animalId" to "animal-0", "type" to "SALE",
            "date" to "28/11/2026", "notes" to "Borrador conservado")))
        compose.onNodeWithTag("discharge-type-SALE").assertIsSelected()
        compose.onNodeWithTag("discharge-notes").performScrollTo().assertTextContains("Borrador conservado")
        review(); compose.onNodeWithTag("discharge-confirm").assertIsDisplayed()
        evidence("confirmacion-texto-grande")
        compose.onNodeWithText("Cancelar").performClick()
        compose.onNodeWithText("Volver a la ficha").performScrollTo().performClick()
        assertEquals(1, backs)
    }
}
