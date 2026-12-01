package com.arete.app.genealogy

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.MainActivity
import com.arete.app.data.repository.DemoGenealogyData
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/** Recorre las rutas reales: ficha completa (HU-20) → familia → ficha del familiar → volver. */
class GenealogyNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun demoNavigatesChildMotherAndBackUsingTheCompleteDetail() {
        val container = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AreteApplication).container
        runBlocking { container.authRepository.saveDemoSession() }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Inicio").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Inicio").performClick()
                compose.onNodeWithText("Leer arete").performClick()
                waitText("Arete H-4")
                openFamily()
                compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag("genealogy-child-${DemoGenealogyData.CHILD_ID}"))
                compose.onNodeWithTag("genealogy-child-${DemoGenealogyData.CHILD_ID}").performClick()
                waitText("Arete C-1")
                compose.onNodeWithText("Volver a la familia").assertExists()
                openFamily()
                compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag("genealogy-parent-mother"))
                compose.onNodeWithTag("genealogy-parent-mother").performClick()
                waitText("Arete H-4")
                compose.onNodeWithTag("detail-back").performClick()
                compose.onNodeWithTag("genealogy-back").performClick()
                waitText("Arete C-1")
                compose.onNodeWithTag("detail-back").performClick()
                compose.onNodeWithTag("genealogy-back").performClick()
                waitText("Arete H-4")
                compose.onNodeWithText("Volver a Inicio").assertExists()
            }
        } finally { runBlocking { container.authRepository.logout() } }
    }

    private fun openFamily() {
        compose.onNodeWithTag("detail-genealogy").performScrollTo().performClick()
        waitText("Datos de ejemplo · prueba local")
    }

    private fun waitText(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
}
