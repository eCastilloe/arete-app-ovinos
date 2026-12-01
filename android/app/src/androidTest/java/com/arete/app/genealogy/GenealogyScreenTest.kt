package com.arete.app.genealogy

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
import com.arete.app.data.model.*
import com.arete.app.ui.screens.genealogy.GenealogyContent
import com.arete.app.ui.screens.genealogy.GenealogyUiState
import com.arete.app.ui.theme.AreteTheme
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GenealogyScreenTest {
    @get:Rule val compose = createComposeRule()
    private val mother = GenealogyAnimal("mother", "79", AnimalSex.FEMALE, AnimalSituation.ACTIVE)
    private val father = GenealogyAnimal("father", "312", AnimalSex.MALE, AnimalSituation.ACTIVE)
    private val fixture = GenealogySnapshot(
        "ranch", "Rancho de ejemplo", GenealogyAnimal("current", "C-1", AnimalSex.FEMALE, AnimalSituation.ACTIVE),
        GenealogyParent("79", mother), GenealogyParent("312", father), emptyList(), isDemo = true
    )
    private val screenState = mutableStateOf(GenealogyUiState(false, fixture))
    private val opened = mutableListOf<String>()
    private var backCount = 0
    private var retryCount = 0

    private fun open(data: GenealogySnapshot = fixture, fontScale: Float = 1f) {
        screenState.value = GenealogyUiState(false, data)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                AreteTheme {
                    GenealogyContent(screenState.value, { backCount++ }, { opened += it }, { retryCount++ })
                }
            }
        }
    }

    private fun reveal(tag: String) {
        compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag(tag))
    }

    @Test fun localMotherAndStudOpenTheCorrectAnimalIds() {
        open()
        reveal("genealogy-parent-mother")
        compose.onNodeWithTag("genealogy-parent-mother").assertHeightIsAtLeast(56.dp).performClick()
        reveal("genealogy-parent-father")
        compose.onNodeWithTag("genealogy-parent-father").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf("mother", "father"), opened)
        compose.onNodeWithTag("genealogy-back").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, backCount)
    }

    @Test fun externalAndUnknownParentsArePlainTextWithoutLinks() {
        open(fixture.copy(mother = GenealogyParent("Externo · EXT-79"), father = GenealogyParent("Desconocido")))
        reveal("genealogy-parent-mother-text")
        compose.onNodeWithTag("genealogy-parent-mother-text").assertTextEquals("Externo · EXT-79").assertHasNoClickAction()
        reveal("genealogy-parent-father-text")
        compose.onNodeWithTag("genealogy-parent-father-text").assertTextEquals("Desconocido").assertHasNoClickAction()
        compose.onNodeWithTag("genealogy-parent-mother").assertDoesNotExist()
        compose.onNodeWithTag("genealogy-parent-father").assertDoesNotExist()
        assertTrue(opened.isEmpty())
    }

    @Test fun threeBirthsKeepSoldAndDeadChildrenAndStillbirthWithoutNavigation() {
        val active = fixture.animal.copy(id = "child1", folio = "C-11")
        val sold = active.copy(id = "child2", folio = "C-12", situation = AnimalSituation.SOLD)
        val dead = active.copy(id = "child3", folio = "C-13", situation = AnimalSituation.DEAD)
        val births = listOf(active, sold, dead).mapIndexed { index, child ->
            GenealogyBirth("birth${index + 1}", LocalDate.of(2026, 11 - index, 20), listOf(
                GenealogyChild("${index + 1}", child, child.sex, true, 1)
            ))
        }.toMutableList()
        births[2] = births[2].copy(children = births[2].children + GenealogyChild("stillbirth", null, AnimalSex.MALE, false, 2))
        open(fixture.copy(animal = mother, mother = GenealogyParent("Desconocida"),
            father = GenealogyParent("Desconocido"), births = births))
        for (index in 1..3) {
            reveal("genealogy-birth-birth$index")
            compose.onNodeWithTag("genealogy-birth-birth$index").assertIsDisplayed()
            reveal("genealogy-child-child$index")
            compose.onNodeWithTag("genealogy-child-child$index").assertHeightIsAtLeast(56.dp).performClick()
        }
        assertEquals(listOf("child1", "child2", "child3"), opened)
        reveal("genealogy-child-child2")
        compose.onNodeWithText("♀ Hembra · Vendido").assertExists()
        reveal("genealogy-child-child3")
        compose.onNodeWithText("♀ Hembra · Muerto").assertExists()
        reveal("genealogy-child-stillbirth-text")
        compose.onNodeWithText("Nació sin vida · sin ficha individual").assertIsDisplayed().assertHasNoClickAction()
    }

    @Test fun childWithoutLinkedBirthIsShownWithoutInventingABirthDate() {
        open(fixture.copy(ungroupedChildren = listOf(fixture.animal.copy(id = "orphan", folio = "C-99"))))
        reveal("genealogy-child-orphan")
        compose.onNodeWithText("Crías sin parto vinculado").assertExists()
        compose.onNodeWithTag("genealogy-child-orphan").performClick()
        assertEquals(listOf("orphan"), opened)
    }

    @Test fun emptyLoadingAndErrorStatesNeverLeaveOldFamilyLinksVisible() {
        open()
        reveal("genealogy-empty")
        compose.onNodeWithText("No hay crías registradas para este animal.").assertIsDisplayed()
        compose.runOnIdle { screenState.value = GenealogyUiState() }
        compose.onNodeWithText("Consultando familia…").assertExists()
        compose.onNodeWithTag("genealogy-parent-mother").assertDoesNotExist()
        compose.runOnIdle { screenState.value = GenealogyUiState(false, error = "Tu sesión venció. Vuelve a entrar.") }
        compose.onNodeWithTag("genealogy-error").assertTextEquals("Tu sesión venció. Vuelve a entrar.")
        compose.onNodeWithTag("genealogy-retry").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, retryCount)
        compose.onNodeWithText("79").assertDoesNotExist()
        compose.runOnIdle {
            screenState.value = GenealogyUiState(false,
                error = "La sesión cambió. Vuelve a abrir la ficha.", canRetry = false)
        }
        compose.onNodeWithTag("genealogy-retry").assertDoesNotExist()
        compose.onNodeWithTag("genealogy-error").assertTextEquals("La sesión cambió. Vuelve a abrir la ficha.")
        compose.onNodeWithTag("genealogy-back").performClick()
        assertEquals(1, backCount)
    }

    @Test fun enlargedTextStaysReadableAndRenderedTextIsAtLeast16sp() {
        open(fontScale = 1.5f)
        for (tag in listOf("genealogy-ranch", "genealogy-parent-mother", "genealogy-parent-father", "genealogy-empty")) {
            reveal(tag)
            compose.onNodeWithTag(tag).assertIsDisplayed()
            val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(nodes.isNotEmpty())
            compose.runOnIdle {
                nodes.forEach { node ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    layouts.forEach { result ->
                        assertTrue("Texto pequeño: ${result.layoutInput.text}", result.layoutInput.style.fontSize.value >= 16f)
                    }
                }
            }
        }
        compose.onNodeWithTag("genealogy-back").assertIsDisplayed().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, backCount)
    }
}
