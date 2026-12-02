package com.arete.app.sabana

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class SabanaNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun actualDemoRouteGeneratesExampleSurvivesRotationAndReturnsHome() {
        val container = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AreteApplication).container
        runBlocking { container.authRepository.saveDemoSession() }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Inicio").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Inicio").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Generar Sábana").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Generar Sábana").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("sabana-generate").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Archivo de prueba · no contiene animales reales").assertExists()
                compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("sabana-generate") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("sabana-generate").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("sabana-save").fetchSemanticsNodes().isNotEmpty() }
                scenario.recreate()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("sabana-share").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("sabana-share").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("sabana-back").performClick()
                compose.onNodeWithText("Leer arete").assertExists()
                compose.onNodeWithText("Ver inventario").assertExists()
            }
        } finally { runBlocking { container.authRepository.logout() } }
    }
}
