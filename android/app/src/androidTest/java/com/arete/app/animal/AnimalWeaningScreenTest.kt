package com.arete.app.animal

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.arete.app.data.model.*
import com.arete.app.data.repository.WeaningContext
import com.arete.app.ui.screens.animal.AnimalWeaningContent
import com.arete.app.ui.screens.animal.WeaningState
import com.arete.app.ui.theme.AreteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AnimalWeaningScreenTest {
    @get:Rule val compose = createComposeRule()
    private val lamb = AnimalRecord("cria", "rancho", AnimalForm(folio = "QA-35", sex = AnimalSex.FEMALE,
        category = AnimalCategory.SUCKLING, birthDate = "01/09/2026"))
    private val state = mutableStateOf(WeaningState(loading = false,
        context = WeaningContext(lamb, "Rancho de prueba", "sesion"), form = WeaningForm(date = "03/12/2026")))
    private var saves = 0
    private var retries = 0
    private var backs = 0
    private fun open() {
        compose.setContent { AreteTheme { AnimalWeaningContent(state.value,
            { state.value = state.value.copy(form = it) }, { saves++ }, { retries++ }, { backs++ }) } }
    }

    @Test fun weightDateDestinationAndSaveWorkWithKeyboardAndLargeTargets() {
        open()
        compose.onNodeWithTag("weaning-kg").performTextInput("18,5")
        compose.onNodeWithTag("weaning-kg").performImeAction()
        compose.onNodeWithTag("weaning-date").performScrollTo().assertTextContains("03/12/2026")
        compose.onNodeWithTag("weaning-destination-recria_reemplazo").performScrollTo()
            .assertHeightIsAtLeast(56.dp).performClick().assertIsSelected()
        compose.onNodeWithTag("weaning-save").performScrollTo().assertHeightIsAtLeast(56.dp)
            .assertTextEquals("Confirmar destete a 18,5 kg").performClick()
        assertEquals(1, saves)
        assertEquals(WeaningForm(WeaningDestination.REPLACEMENT, "18,5", "03/12/2026"), state.value.form)
    }

    @Test fun aMaleOnlyOffersFatteningOrSale() {
        state.value = state.value.copy(context = state.value.context!!.copy(animal = lamb.copy(form = lamb.form.copy(sex = AnimalSex.MALE))))
        open()
        compose.onNodeWithTag("weaning-destination-recria_reemplazo").assertDoesNotExist()
        compose.onNodeWithTag("weaning-destination-engorda").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("weaning-destination-venta").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(WeaningDestination.SALE, state.value.form.destination)
    }

    @Test fun errorsPreserveFieldsAndAnUnconfirmedSaveRequiresReload() {
        state.value = state.value.copy(form = WeaningForm(WeaningDestination.SALE, "17,5", "03/12/2026"),
            error = "Actualiza la ficha antes de volver a destetar.", reloadRequired = true)
        open()
        compose.onNodeWithTag("weaning-kg").assertTextContains("17,5").assertIsNotEnabled()
        compose.onNodeWithTag("weaning-save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("weaning-error").performScrollTo().assertTextEquals("Actualiza la ficha antes de volver a destetar.")
        compose.onNodeWithTag("weaning-reload").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, retries)
        assertEquals(0, saves)
    }

    @Test fun savingDisablesCaptureAndBackUntilTheResponse() {
        state.value = state.value.copy(saving = true)
        open()
        compose.onNodeWithTag("weaning-kg").assertIsNotEnabled()
        compose.onNodeWithTag("weaning-destination-engorda").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("weaning-save").performScrollTo().assertIsNotEnabled().assertTextEquals("Guardando…")
        compose.onNodeWithTag("weaning-back").assertDoesNotExist()
    }

    @Test fun unavailableAnimalShowsOnlyExplanationRetryAndBack() {
        state.value = WeaningState(loading = false, error = "No tienes permiso para registrar destetes.", reloadRequired = true)
        open()
        compose.onNodeWithTag("weaning-save").assertDoesNotExist()
        compose.onNodeWithTag("weaning-error").assertTextEquals("No tienes permiso para registrar destetes.")
        compose.onNodeWithTag("weaning-back").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, backs)
    }
}
