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

class DiagnosisScreenTest {
    @get:Rule val compose = createComposeRule()
    private val day = LocalDate.of(2026, 11, 26)
    private val event = BreedingEvent("e1", "h1", "101", "IA", LocalDate.of(2026, 7, 1), null,
        "pendiente", "en_curso", day, day.plusDays(4))
    private val state = mutableStateOf(DiagnosisState(loading = false,
        context = BreedingContext("r1", "Rancho de prueba", "s1", emptyList(), emptyList()), events = listOf(event)))
    private val diagnoses = mutableListOf<Diagnosis>()
    private var reloads = 0
    private var exits = 0
    private fun open() { compose.setContent { AreteTheme {
        DiagnosisContent(state.value, { _, value -> diagnoses += value }, { reloads++ }, { exits++ })
    } } }

    @Test fun emptyNeedsConfirmationAndExplainsLactationException() {
        open()
        compose.onNodeWithTag("diagnosis-empty-101").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertTrue(diagnoses.isEmpty())
        compose.onNodeWithText("Se cierra este empadre y se quitan sus avisos de parto. La hembra vuelve a Mantenimiento, salvo que todavía esté en lactancia.")
            .assertIsDisplayed()
        compose.onNodeWithText("Cancelar", substring = false).performClick()
        assertTrue(diagnoses.isEmpty())
        compose.onNodeWithTag("diagnosis-empty-101").performClick()
        compose.onNodeWithTag("diagnosis-empty-confirm").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf(Diagnosis.EMPTY), diagnoses)
    }

    @Test fun pendingDiagnosisDisablesBothActionsAndBackUntilResponse() {
        state.value = state.value.copy(busyId = "e1")
        open()
        compose.onNodeWithTag("diagnosis-pregnant-101").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("diagnosis-empty-101").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("diagnosis-back").performScrollTo().assertIsNotEnabled()
        state.value = state.value.copy(busyId = null, events = listOf(event.copy(status = "gestante")))
        compose.onNodeWithTag("diagnosis-pregnant-101").assertDoesNotExist()
        compose.onNodeWithText("Estado: gestante").assertExists()
        compose.onNodeWithTag("diagnosis-back").performScrollTo().performClick()
        assertEquals(1, exits)
    }

    @Test fun emptyListAndConnectionErrorCanBeRefreshed() {
        state.value = state.value.copy(events = emptyList(), error = "Sin señal. Intenta de nuevo.")
        open()
        compose.onNodeWithTag("diagnosis-empty").assertTextEquals("No hay empadres en curso para diagnosticar.")
        compose.onNodeWithTag("diagnosis-error").assertTextEquals("Sin señal. Intenta de nuevo.")
        compose.onNodeWithTag("diagnosis-reload").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, reloads)
    }
}
