package com.arete.app.breeding

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.arete.app.data.model.*
import com.arete.app.data.repository.BreedingContext
import com.arete.app.ui.screens.breeding.*
import com.arete.app.ui.theme.AreteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** Formularios de HU-38: interacción real de Compose con datos controlados, sin escribir en Render. */
class BreedingScreenTest {
    @get:Rule val compose = createComposeRule()
    private fun animal(id: String, folio: String, sex: AnimalSex) = AnimalRecord(id, "rancho-1",
        AnimalForm(folio = folio, sex = sex, category = if (sex == AnimalSex.FEMALE) AnimalCategory.EWE else AnimalCategory.STUD))
    private val context = BreedingContext("rancho-1", "Rancho de prueba", "sesion-1",
        listOf(animal("h1", "101", AnimalSex.FEMALE), animal("h2", "102", AnimalSex.FEMALE)),
        listOf(animal("s1", "287", AnimalSex.MALE)))
    private val initial = BreedingState(loading = false, context = context, form = BreedingForm(startDate = "01/07/2026"))
    private val state = mutableStateOf(initial)
    private var saved: BreedingForm? = null
    private var exits = 0
    private fun open() {
        compose.setContent { AreteTheme {
            BreedingContent(state.value, { state.value = state.value.copy(form = it) }, { id ->
                val form = state.value.form
                state.value = state.value.copy(form = form.copy(selected = if (id in form.selected) form.selected - id else form.selected + id))
            }, { saved = state.value.form }, {}, { exits++ })
        } }
    }

    @Test fun searchesSelectsSeveralFemalesAndSendsRanchSireWithMnDates() {
        open()
        compose.onNodeWithTag("breeding-female-101").assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("breeding-search").performTextInput("sin coincidencia")
        compose.onNodeWithTag("breeding-search").performImeAction()
        compose.onNodeWithTag("breeding-no-results").assertExists()
        compose.onNodeWithTag("breeding-search").performTextClearance()
        compose.onNodeWithTag("breeding-female-102").performScrollTo().performClick()
        compose.onNodeWithTag("breeding-sire-287").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("breeding-end").performScrollTo().performTextInput("30/07/2026")
        compose.onNodeWithTag("breeding-end").performImeAction()
        compose.onNodeWithTag("breeding-save").performScrollTo().assertHeightIsAtLeast(56.dp)
            .assertTextEquals("Guardar empadre de 2 hembras").performClick()
        assertEquals(setOf("h1", "h2"), saved!!.selected)
        assertEquals("s1", saved!!.sireId)
        assertEquals("30/07/2026", saved!!.endDate)
    }

    @Test fun iaAndTeHideRangeAndExternalSelectionClearsRanchSire() {
        state.value = initial.copy(form = initial.form.copy(sireId = "s1", endDate = "30/07/2026"))
        open()
        compose.onNodeWithTag("breeding-method-IA").performScrollTo().performClick()
        compose.onNodeWithTag("breeding-end").assertDoesNotExist()
        assertEquals("", state.value.form.endDate)
        compose.onNodeWithTag("breeding-sire-external").performScrollTo().performClick()
        compose.onNodeWithTag("breeding-external").performScrollTo().performTextInput("Pajilla de prueba")
        compose.onNodeWithTag("breeding-external").performImeAction()
        assertNull(state.value.form.sireId)
        compose.onNodeWithTag("breeding-method-TE").performScrollTo().performClick()
        compose.onNodeWithTag("breeding-end").assertDoesNotExist()
        assertEquals(BreedingMethod.EMBRYO, state.value.form.method)
        assertEquals("Pajilla de prueba", state.value.form.externalSire)
    }

    @Test fun successShowsWindowForEachFemaleAndReturnsHome() {
        val day = LocalDate.of(2026, 11, 26)
        state.value = initial.copy(saved = listOf("101", "102").map {
            BreedingEvent("e$it", "h$it", it, "MN", LocalDate.of(2026, 7, 1), null, "pendiente", "en_curso", day, day.plusDays(4))
        })
        open()
        for (folio in listOf("101", "102")) compose.onNodeWithTag("breeding-result-$folio")
            .assertTextEquals("$folio · Parto probable: 26/11/2026 al 30/11/2026")
        compose.onNodeWithTag("breeding-finish").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, exits)
        compose.onNodeWithTag("breeding-save").assertDoesNotExist()
    }

    @Test fun permissionFailureShowsNoFormAndOffersExit() {
        state.value = BreedingState(loading = false, error = "No tienes permiso de captura en este rancho.", reloadRequired = true)
        open()
        compose.onNodeWithTag("breeding-error").assertTextEquals("No tienes permiso de captura en este rancho.")
        compose.onNodeWithTag("breeding-save").assertDoesNotExist()
        compose.onNodeWithTag("breeding-cancel").performClick()
        assertEquals(1, exits)
    }
}
