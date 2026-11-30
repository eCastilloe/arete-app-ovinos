package com.arete.app.sabana

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arete.app.data.model.SabanaContext
import com.arete.app.data.model.SabanaDocument
import com.arete.app.data.model.SabanaReady
import com.arete.app.ui.screens.sabana.SabanaContent
import com.arete.app.ui.screens.sabana.SabanaUiState
import com.arete.app.ui.screens.sabana.SabanaViewModel
import com.arete.app.ui.theme.AreteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SabanaScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = SabanaContext("ranch-a", "Rancho de ejemplo", "demo", true, true)
    private val state = mutableStateOf(SabanaUiState(context, isLoading = false, isOnline = true))
    private var generated = 0
    private var retried = 0
    private var back = 0
    private val saved = mutableListOf<SabanaReady>()
    private val shared = mutableListOf<SabanaReady>()
    private fun open(fontScale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                AreteTheme {
                    SabanaContent(state.value,
                        { state.value = state.value.copy(from = it) },
                        { state.value = state.value.copy(to = it) },
                        { state.value = state.value.copy(includeInactive = it) },
                        { generated++ }, { retried++ }, { back++ }, { saved += it }, { shared += it })
                }
            }
        }
    }

    @Test fun birthDateFieldsAndInactiveChoiceAreClearAndEditable() {
        open()
        compose.onNodeWithText("Fechas de nacimiento").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("sabana-from").performScrollTo().performTextInput("2026-11-01")
        compose.onNodeWithTag("sabana-to").performScrollTo().performTextInput("2026-11-29")
        compose.onNodeWithTag("sabana-to").performImeAction()
        compose.onNodeWithTag("sabana-to").assertIsNotFocused()
        compose.onNodeWithTag("sabana-from").assertIsNotFocused()
        compose.onNodeWithTag("sabana-include-inactive").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("sabana-generate").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals("2026-11-01", state.value.from)
        assertEquals("2026-11-29", state.value.to)
        assertTrue(state.value.includeInactive)
        assertEquals(1, generated)
    }

    @Test fun offlineShowsExactMessageAndPreventsGeneration() {
        state.value = state.value.copy(isOnline = false)
        open()
        compose.onNodeWithTag("sabana-offline").assertTextEquals(SabanaViewModel.OFFLINE_MESSAGE)
        compose.onNodeWithTag("sabana-generate").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("sabana-ready").assertDoesNotExist()
    }

    @Test fun noExportPermissionHidesFormAndFileActions() {
        state.value = state.value.copy(context = context.copy(canExport = false, isDemo = false))
        open()
        compose.onNodeWithTag("sabana-no-permission").assertIsDisplayed()
        listOf("sabana-generate", "sabana-from", "sabana-save", "sabana-share").forEach {
            compose.onNodeWithTag(it).assertDoesNotExist()
        }
    }

    @Test fun demoIsExplicitAndSaveShareRequireUserActions() {
        val ready = SabanaReady(context, SabanaDocument("PRUEBA_sin_animales.xlsx", byteArrayOf(1), true))
        state.value = state.value.copy(ready = ready)
        open()
        compose.onNodeWithTag("sabana-demo").assertTextEquals("Archivo de prueba · no contiene animales reales")
        assertTrue(saved.isEmpty()); assertTrue(shared.isEmpty())
        compose.onNodeWithTag("sabana-save").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("sabana-share").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf(ready), saved)
        assertEquals(listOf(ready), shared)
    }

    @Test fun sessionInvalidationRemovesPreviousFileAndAllowsReturn() {
        state.value = state.value.copy(ready = SabanaReady(context, SabanaDocument("uno.xlsx", byteArrayOf(1))))
        open()
        compose.runOnIdle {
            state.value = SabanaUiState(isLoading = false, sessionInvalidated = true,
                error = "La sesión o el rancho cambió. Vuelve a abrir la Sábana.")
        }
        compose.onNodeWithTag("sabana-share").assertDoesNotExist()
        compose.onNodeWithTag("sabana-save").assertDoesNotExist()
        compose.onNodeWithTag("sabana-retry").assertDoesNotExist()
        compose.onNodeWithTag("sabana-error").assertExists()
        compose.onNodeWithTag("sabana-back").assertIsDisplayed().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, back)
    }

    @Test fun loadingErrorCanRetryWithoutShowingOldForm() {
        state.value = SabanaUiState(isLoading = false, isOnline = true, error = "No pudimos conectar.")
        open()
        compose.onNodeWithTag("sabana-error").assertTextEquals("No pudimos conectar.")
        compose.onNodeWithTag("sabana-retry").assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("sabana-from").assertDoesNotExist()
        assertEquals(1, retried)
    }

    @Test fun largeTextRemainsScrollableAndRenderedTextIsAtLeast16sp() {
        state.value = state.value.copy(ready = SabanaReady(context, SabanaDocument("PRUEBA.xlsx", byteArrayOf(1), true)))
        open(fontScale = 1.5f)
        for (tag in listOf("sabana-ranch", "sabana-from", "sabana-to", "sabana-include-inactive", "sabana-save", "sabana-share")) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(nodes.isNotEmpty())
            compose.runOnIdle {
                nodes.forEach { node ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    layouts.forEach { result -> assertTrue("Texto pequeño: ${result.layoutInput.text}",
                        result.layoutInput.style.fontSize.value >= 16f) }
                }
            }
        }
        compose.onNodeWithTag("sabana-back").assertIsDisplayed().assertHeightIsAtLeast(56.dp)
    }
}
