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

/** Exercises the actual routes/factories; HU-20 still owns the complete destination detail. */
class GenealogyNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun demoNavigatesChildMotherAndBackUsingTheExistingDetailRoute() {
        val container = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AreteApplication).container
        runBlocking { container.authRepository.saveDemoSession() }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Inicio").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Inicio").performClick()
                compose.onNodeWithText("Leer arete").performClick()
                waitText("Ver familia")
                compose.onNodeWithText("Identificador: ${DemoGenealogyData.MOTHER_ID}").assertExists()
                compose.onNodeWithText("Ver familia").performClick()
                waitText("Datos de ejemplo · prueba local")
                compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag("genealogy-child-${DemoGenealogyData.CHILD_ID}"))
                compose.onNodeWithTag("genealogy-child-${DemoGenealogyData.CHILD_ID}").performClick()
                compose.onNodeWithText("Identificador: ${DemoGenealogyData.CHILD_ID}").assertExists()
                compose.onNodeWithText("Ver familia").performClick()
                waitText("Datos de ejemplo · prueba local")
                compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag("genealogy-parent-mother"))
                compose.onNodeWithTag("genealogy-parent-mother").performClick()
                compose.onNodeWithText("Identificador: ${DemoGenealogyData.MOTHER_ID}").assertExists()
                compose.onNodeWithText("Volver", substring = false).performClick()
                compose.onNodeWithTag("genealogy-back").assertExists()
                compose.onNodeWithTag("genealogy-back").performClick()
                compose.onNodeWithText("Identificador: ${DemoGenealogyData.CHILD_ID}").assertExists()
                compose.onNodeWithText("Volver", substring = false).performClick()
                compose.onNodeWithTag("genealogy-back").performClick()
                compose.onNodeWithText("Identificador: ${DemoGenealogyData.MOTHER_ID}").assertExists()
            }
        } finally { runBlocking { container.authRepository.logout() } }
    }

    private fun waitText(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
}
