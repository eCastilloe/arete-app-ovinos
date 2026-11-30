package com.arete.app.animal

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.MainActivity
import com.arete.app.data.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class AnimalDischargeNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun inventoryToDetailToDischargeThenBajasAndHome() {
        val android = InstrumentationRegistry.getInstrumentation().targetContext
        val app = (android.applicationContext as AreteApplication).container
        val file = File(android.filesDir, "hu19-demo/animals.json")
        val previous = file.takeIf { it.exists() }?.readBytes()
        val session = runBlocking { app.tokenStorage.getSession() }
        try {
            val animal = runBlocking {
                app.authRepository.saveDemoSession()
                app.animalEditorRepository.save(null, AnimalForm(folio = "PRUEBA-HU22-${UUID.randomUUID().toString().take(4)}",
                    birthDate = "01/01/2020", breed = "Dorper", color = "Blanco", reason = EntryReason.PURCHASE), null)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("inventory-search").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("inventory-search").performTextReplacement(animal.form.folio)
                compose.onNodeWithTag("inventory-search").performImeAction()
                compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("open-${animal.id}"))
                compose.onNodeWithTag("open-${animal.id}").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("open-discharge").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("open-discharge").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("discharge-type-SALE").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("discharge-type-SALE").performClick()
                compose.onNodeWithTag("discharge-review").performScrollTo().performClick()
                compose.onNodeWithTag("discharge-confirm").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("inventory-search").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("inventory-search").performTextReplacement(animal.form.folio)
                compose.onNodeWithTag("inventory-search").performImeAction()
                compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("inventory-empty"))
                compose.onNodeWithTag("inventory-empty").assertIsDisplayed()
                compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("show-discharged"))
                compose.onNodeWithTag("show-discharged").performClick()
                compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("open-${animal.id}"))
                compose.onNodeWithTag("animal-${animal.id}").assertExists()
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                automation.waitForIdle(500, 5000)
                val bitmap = automation.takeScreenshot()
                val folder = File(android.getExternalFilesDir(null), "hu22-evidence").also { it.mkdirs() }
                File(folder, "inventario-bajas.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
                bitmap.recycle()
                compose.onNodeWithTag("open-${animal.id}").performClick()
                // En la ficha de HU-20 la etiqueta "Situación" y su valor son textos separados.
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Vendido").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Situación").assertExists()
                compose.onNodeWithTag("open-discharge").assertDoesNotExist()
                compose.onNodeWithTag("detail-back").performClick()
                compose.onNodeWithText("Inicio").performClick()
                compose.onNodeWithText("Leer arete").assertIsDisplayed()
            }
            assertEquals(AnimalSituation.SOLD, runBlocking { app.animalDischargeRepository.loadDischarge(animal.id) }.animal.situation)
        } finally {
            if (previous == null) file.delete() else file.writeBytes(previous)
            runBlocking { app.tokenStorage.saveSession(session) }
        }
    }
}
