package com.arete.app.animal

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arete.app.data.model.*
import com.arete.app.data.repository.WeighingContext
import com.arete.app.ui.screens.animal.AnimalWeighingContent
import com.arete.app.ui.screens.animal.WeighingState
import com.arete.app.ui.theme.AreteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimalWeighingScreenTest {
    @get:Rule val compose = createComposeRule()
    private val male = AnimalRecord("animal", "ranch", AnimalForm(folio = "312", sex = AnimalSex.MALE, birthDate = "06/08/2026"))
    private val loaded = WeighingState(loading = false, context = WeighingContext(male, "Rancho", "session", null),
        form = WeighingForm(WeighingType.D120, date = "02/12/2026"), suggested = WeighingType.D120)
    private var saves = 0
    private var confirms = 0
    private var dismisses = 0

    private fun open(initial: WeighingState) {
        compose.setContent {
            var state by remember { mutableStateOf(initial) }
            AreteTheme { AnimalWeighingContent(state, { state = state.copy(form = it) }, { saves++ },
                { confirms++ }, { dismisses++ }, {}, {}) }
        }
    }

    // CA-N04.2: con el tipo ya sugerido y el foco en los kg, basta escribir el número y un toque.
    @Test fun weighsWithNumberAndOneTapOnSave() {
        open(loaded)
        compose.onNodeWithTag("weighing-kg").assertIsFocused().performTextInput("28.5")
        compose.onNodeWithTag("weighing-save").performScrollTo().assertTextEquals("Guardar 28.5 kg").performClick()
        assertEquals(1, saves)
    }

    @Test fun warningOffersConfirmAndChange() {   // CA-08.2
        open(loaded.copy(warning = AGE_WARNING))
        compose.onNodeWithTag("weighing-warning").assertIsDisplayed()
        compose.onNodeWithText("Edad fuera de rango (±10 días)").assertIsDisplayed()
        compose.onNodeWithTag("weighing-warning-confirm").assertTextEquals("Guardar de todos modos").performClick()
        compose.onNodeWithTag("weighing-warning-change").assertTextEquals("Cambiar tipo").performClick()
        assertEquals(1, confirms)
        assertEquals(1, dismisses)
    }

    @Test fun circumferenceOnlyForMales() {
        open(loaded)
        compose.onNodeWithTag("weighing-circumference").performScrollTo().assertIsDisplayed()
    }

    @Test fun femaleHasNoCircumference() {
        val female = male.copy(form = male.form.copy(sex = AnimalSex.FEMALE))
        open(loaded.copy(context = loaded.context!!.copy(animal = female)))
        compose.onNodeWithTag("weighing-circumference").assertDoesNotExist()
    }

    @Test fun suggestedTypeIsLabelled() {
        open(loaded)
        compose.onNodeWithTag("weighing-type-d120").assertTextContains("Sugerido por la edad", substring = true)
        compose.onNodeWithTag("weighing-type-control").assertTextEquals("Control")
    }

    @Test fun registeredMilestoneIsDisabled() {
        open(loaded.copy(registered = setOf(WeighingType.D120), suggested = WeighingType.CONTROL,
            form = loaded.form.copy(type = WeighingType.CONTROL)))
        compose.onNodeWithTag("weighing-type-d120").assertIsNotEnabled()
            .assertTextContains("Ya registrado", substring = true)
    }

    @Test fun typeChangesWithOneTap() {
        open(loaded)
        compose.onNodeWithTag("weighing-type-control").performClick()
        compose.onNodeWithTag("weighing-type-control").assertIsSelected()
    }
}
