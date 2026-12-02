package com.arete.app.birth

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.arete.app.data.model.*
import com.arete.app.ui.screens.birth.BirthDetailContent
import com.arete.app.ui.screens.birth.BirthDetailState
import com.arete.app.ui.screens.birth.BirthPhotoState
import com.arete.app.ui.screens.genealogy.GenealogyContent
import com.arete.app.ui.screens.genealogy.GenealogyUiState
import com.arete.app.ui.theme.AreteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** HU-27: detalle de parto bloqueado (CA-06.4), marcas de la Asociación y foto. */
class BirthDetailScreenTest {
    @get:Rule val compose = createComposeRule()
    private val opened = mutableListOf<String>()
    private var retries = 0
    private var photoRetries = 0
    private val detail = BirthDetail("parto-1", "rancho-1", "m-101", "101", LocalDate.of(2026, 11, 18), 2, 1,
        BirthStatus.REGISTERED, false,
        listOf(BirthDetailLamb(1, AnimalSex.FEMALE, true, 3.2, "c1", "101-261118-1"),
            BirthDetailLamb(2, AnimalSex.MALE, false, null, null, null)), listOf("foto-1"))
    private val state = mutableStateOf(BirthDetailState(false, detail, photo = BirthPhotoState.Loading))

    private fun open(value: BirthDetailState) {
        state.value = value
        compose.setContent { AreteTheme { BirthDetailContent(state.value, {}, { opened += it }, { retries++ }, { photoRetries++ }) } }
    }

    // CA-06.4: Productor y Encargado no ven opciones de editar ni de borrar.
    @Test fun lockedBirthHasNoEditOrDeleteOptions() {
        open(state.value)
        compose.onNodeWithTag("birth-detail-title").assertTextEquals("Parto del 18/11/2026")
        compose.onNodeWithTag("birth-detail-lock").assert(hasAnyDescendant(hasText("🔒 Parto bloqueado")))
        listOf("Editar", "Borrar", "Eliminar", "Modificar parto", "Guardar").forEach {
            compose.onAllNodes(hasText(it, substring = true, ignoreCase = true) and hasClickAction()).assertCountEquals(0)
        }
    }

    @Test fun showsTypeLiveSummaryAndLambsThatOpenTheirFicha() {
        open(state.value)
        compose.onNodeWithTag("birth-detail-type").assert(hasAnyDescendant(hasText("Gemelar · 2 crías")))
        compose.onNodeWithTag("birth-detail-live").assertTextEquals("1 cría viva — elegible para arete SINIIGA")
        compose.onNodeWithTag("birth-detail-lamb-1").performScrollTo().assertHeightIsAtLeast(56.dp)
            .assert(hasAnyDescendant(hasText("Cría 1 · ♀ Hembra · Nació viva"))).performClick()
        compose.onNodeWithTag("birth-detail-lamb-2").performScrollTo()
            .assert(hasAnyDescendant(hasText("Sin peso al nacer"))).assert(hasClickAction().not())
        compose.onNodeWithTag("birth-detail-mother").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf("c1", "m-101"), opened)
    }

    // CA de HU-27: marca 'Alta extemporánea' o 'Corregido' cuando aplique.
    @Test fun showsAssociationMarks() {
        open(BirthDetailState(false, detail.copy(status = BirthStatus.CORRECTED, lateRegistration = true)))
        compose.onNodeWithTag("birth-detail-mark-Alta extemporánea").assertIsDisplayed()
        compose.onNodeWithTag("birth-detail-mark-Corregido").assertIsDisplayed()
        state.value = BirthDetailState(false, detail)
        compose.onNodeWithTag("birth-detail-mark-Corregido").assertDoesNotExist()
    }

    @Test fun pendingPhotoAndPhotoErrorKeepTheBirthVisible() {
        open(BirthDetailState(false, detail, photo = BirthPhotoState.Shown(BirthDetailPhoto.Pending(null))))
        compose.onNodeWithTag("birth-detail-photo-pending").performScrollTo().assertIsDisplayed()
        state.value = BirthDetailState(false, detail, photo = BirthPhotoState.Error)
        compose.onNodeWithTag("birth-detail-photo-retry").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.onNodeWithTag("birth-detail-lock").assertExists()
        assertEquals(1, photoRetries)
    }

    @Test fun notFoundOffersRetry() {
        open(BirthDetailState(false, error = "No encontramos este parto en el rancho activo."))
        compose.onNodeWithTag("birth-detail-error").assertTextEquals("No encontramos este parto en el rancho activo.")
        compose.onNodeWithTag("birth-detail-retry").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, retries)
    }

    // La familia (HU-23) abre el detalle de cada parto; en modo demo no hay detalle.
    @Test fun genealogyOpensTheBirthDetail() {
        val mother = GenealogyAnimal("m-101", "101", AnimalSex.FEMALE, AnimalSituation.ACTIVE)
        val birth = GenealogyBirth("parto-1", LocalDate.of(2026, 11, 18), emptyList())
        val snapshot = GenealogySnapshot("rancho-1", "Rancho", mother, GenealogyParent("Desconocida"), GenealogyParent("Desconocido"),
            listOf(birth))
        val genealogy = mutableStateOf(GenealogyUiState(false, snapshot))
        compose.setContent { AreteTheme { GenealogyContent(genealogy.value, {}, {}, {}, onBirthClick = { opened += it }) } }
        compose.onNodeWithTag("genealogy-list").performScrollToNode(hasTestTag("genealogy-birth-open-parto-1"))
        compose.onNodeWithTag("genealogy-birth-open-parto-1").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(listOf("parto-1"), opened)
        genealogy.value = GenealogyUiState(false, snapshot.copy(isDemo = true))
        compose.onNodeWithTag("genealogy-birth-open-parto-1").assertDoesNotExist()
    }
}
