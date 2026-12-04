package com.arete.app.animal

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.arete.app.ui.screens.animal.*
import com.arete.app.ui.screens.inventory.*
import com.arete.app.ui.theme.AreteTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class AnimalDetailScreenTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private val day = LocalDate.of(2026, 11, 12)
    private val female = AnimalRecord("a1", "r1", AnimalForm(folio = "79", birthDate = "01/08/2026",
        breed = "Dorper", color = "Blanco", reproductiveState = "Gestante"), lastWeightKg = 40.5,
        lastTesticularCircumferenceCm = 32.0)
    private fun detail(animal: AnimalRecord = female, edit: Boolean = true) =
        AnimalDetail(animal, "Rancho de ejemplo", "Desconocida", "Desconocido", edit, true)
    private var backCalls = 0
    private var homeCalls = 0
    private var edited: String? = null

    @After fun cleanup() { compose.runOnIdle { store.clear() } }
    private fun open(value: AnimalDetail, scale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                AreteTheme { AnimalDetailContent(AnimalDetailState(false, value, onDate = day), {}, { backCalls++ }, { homeCalls++ }, { edited = it }) }
            }
        }
    }
    @Test fun femaleHasAgeLabelPinkHeaderAndNeverCircumference() {
        open(detail())
        compose.onNodeWithTag("detail-female").assertIsDisplayed()
        compose.onNodeWithText("♀ Hembra").assertIsDisplayed()
        compose.onNodeWithTag("detail-age").performScrollTo().assertTextEquals("3 meses 11 días")
        compose.onNodeWithText("Gestante").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("40.5 kg").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("detail-circumference").assertDoesNotExist()
    }
    @Test fun maleHasBlueHeaderAndCircumference() {
        open(detail(female.copy(form = female.form.copy(sex = AnimalSex.MALE, category = AnimalCategory.STUD, destination = "Semental"))))
        compose.onNodeWithTag("detail-male").assertIsDisplayed()
        compose.onNodeWithText("♂ Macho").assertIsDisplayed()
        compose.onNodeWithText("32.0 cm").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Estado reproductivo").assertDoesNotExist()
    }
    @Test fun birthWeightFallbackIsExplicitAndAllRenderedTextIsAtLeast16sp() {
        open(detail(female.copy(lastWeightKg = null)).copy(birthWeightKg = 3.2))
        compose.onNodeWithText("3.2 kg (al nacer)").performScrollTo().assertIsDisplayed()
        val textNodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue(textNodes.isNotEmpty())
        compose.runOnIdle {
            textNodes.forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                layouts.forEach { assertTrue("Texto menor a 16 sp: ${it.layoutInput.text}", it.layoutInput.style.fontSize.value >= 16f) }
            }
        }
        compose.onNodeWithTag("detail-edit").performScrollTo().assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("detail-home").performScrollTo().assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("detail-back").assertHeightIsAtLeast(56.dp)
    }
    @Test fun missingWeightUnknownDateAndDischargeAreExplicit() {
        open(detail(female.copy(form = female.form.copy(birthDate = ""), lastWeightKg = null, situation = AnimalSituation.SOLD)))
        compose.onNodeWithTag("detail-age").performScrollTo().assertTextEquals("Edad no disponible")
        compose.onNodeWithText("Vendido").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sin pesaje").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sin foto").performScrollTo().assertIsDisplayed()
    }
    @Test fun readOnlyHasNoEditingAndCanGoBack() {
        open(detail(edit = false))
        compose.onNodeWithTag("detail-edit").assertDoesNotExist()
        compose.onNodeWithTag("detail-back").assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, backCalls)
    }
    @Test fun largeTextStillAllowsEditingAndHome() {
        open(detail(), 1.5f)
        compose.onNodeWithTag("detail-edit").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals("a1", edited)
        compose.onNodeWithTag("detail-home").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        assertEquals(1, homeCalls)
    }
    @Test fun failedLoadRetriesAndRefreshClearsStaleData() {
        var attempts = 0
        lateinit var model: AnimalDetailViewModel
        compose.runOnUiThread {
            model = AnimalDetailViewModel(AnimalDetailRepository {
                attempts++
                if (attempts != 2) throw IOException()
                detail()
            }, SavedStateHandle(mapOf("animalId" to "a1")), { day })
            store.put("detail", model)
        }
        compose.setContent {
            val state by model.state.collectAsState()
            AreteTheme { AnimalDetailContent(state, model::reload, {}, {}, {}) }
        }
        compose.waitUntil(10_000) { !model.state.value.loading }
        compose.onNodeWithTag("detail-error").assertIsDisplayed()
        compose.onNodeWithTag("detail-retry").assertHeightIsAtLeast(56.dp).performClick()
        compose.waitUntil(10_000) { !model.state.value.loading && model.state.value.detail != null }
        compose.onNodeWithText("Arete 79").assertIsDisplayed()
        compose.runOnIdle { model.reload() }
        compose.waitUntil(10_000) { !model.state.value.loading }
        compose.onNodeWithText("Arete 79").assertDoesNotExist()
        assertNull(model.state.value.detail)
    }
    private val acceptanceWeights = WeightHistory(
        points = listOf(WeightPoint("nacimiento", LocalDate.of(2026, 6, 1), 3.2, 0),
            WeightPoint("destete", LocalDate.of(2026, 7, 31), 17.0, 60)),
        segments = listOf(WeightSegment("nacimiento", LocalDate.of(2026, 6, 1), "destete",
            LocalDate.of(2026, 7, 31), 60, 13.8, 0.23)),
        gdpBirthToWeaning = 0.23, gdpWeaningTo150 = null)

    @Test fun weightsShowAcceptanceGdpTableAndSegments() {
        // HU-36 / CA-15.2: 3.2 kg al nacer y 17.0 kg al destete 60 días después → 0.230 kg/día.
        compose.setContent { AreteTheme { AnimalDetailContent(AnimalDetailState(false, detail(), onDate = day,
            weights = AnimalWeightsState.Loaded(acceptanceWeights)), {}, {}, {}, {}) } }
        compose.onNodeWithTag("weights-gdp-birth-weaning").performScrollTo()
            .assert(hasAnyDescendant(hasText("0.230 kg/día")))
        compose.onNodeWithTag("weights-point-0").performScrollTo().assert(hasAnyDescendant(hasText("Al nacer · 01/06/2026")))
        compose.onNodeWithTag("weights-point-1").performScrollTo().assert(hasAnyDescendant(hasText("17.0 kg · 60 días de edad")))
        compose.onNodeWithTag("weights-segment-0").performScrollTo()
            .assert(hasAnyDescendant(hasText("Al nacer → Destete")))
            .assert(hasAnyDescendant(hasText("60 días · +13.8 kg · 0.230 kg/día")))
        compose.onNodeWithTag("weights-gdp-weaning-150").performScrollTo()
            .assert(hasAnyDescendant(hasText("Sin dato: falta el destete o el peso a 150 días")))
    }
    @Test fun weightsFailureKeepsDetailAndRetriesOnlyWeights() {
        var detailCalls = 0
        var weightCalls = 0
        lateinit var model: AnimalDetailViewModel
        compose.runOnUiThread {
            model = AnimalDetailViewModel(AnimalDetailRepository { detailCalls++; detail() },
                SavedStateHandle(mapOf("animalId" to "a1")), { day },
                AnimalWeightsRepository { weightCalls++; if (weightCalls == 1) throw IOException() else acceptanceWeights })
            store.put("weights", model)
        }
        compose.setContent {
            val state by model.state.collectAsState()
            AreteTheme { AnimalDetailContent(state, model::reload, {}, {}, {}, onRetryWeights = model::reloadWeights) }
        }
        compose.waitUntil(10_000) { model.state.value.weights == AnimalWeightsState.Error }
        compose.onNodeWithText("Arete 79").assertIsDisplayed()
        compose.onNodeWithTag("weights-error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("weights-retry").performScrollTo().assertHeightIsAtLeast(56.dp).performClick()
        compose.waitUntil(10_000) { model.state.value.weights is AnimalWeightsState.Loaded }
        compose.onNodeWithTag("weights-gdp-birth-weaning").performScrollTo().assert(hasAnyDescendant(hasText("0.230 kg/día")))
        assertEquals(1, detailCalls)
        assertEquals(2, weightCalls)
    }
    @Test fun demoSessionExplainsWeightsAreUnavailable() {
        compose.setContent { AreteTheme { AnimalDetailContent(AnimalDetailState(false, detail(), onDate = day,
            weights = AnimalWeightsState.Unavailable), {}, {}, {}, {}) } }
        compose.onNodeWithText("El historial de pesos no está disponible en modo de prueba.").performScrollTo().assertIsDisplayed()
    }
    @Test fun inventoryAllowsReadingWithoutEditingAndPassesImmutableId() {
        var selected: String? = null
        compose.setContent {
            AreteTheme { InventoryContent(InventoryUiState(isLoading = false, ranchName = "Rancho de ejemplo",
                animals = listOf(female.toInventory()), canEdit = false), {}, {}, {}, {}, {},
                onOpen = { selected = it }) }
        }
        compose.onNodeWithTag("open-a1").performScrollTo().performClick()
        assertEquals("a1", selected)
        compose.onNodeWithTag("edit-a1").assertDoesNotExist()
    }

    /** HU-43: el aviso de la ficha dice el estado y, si se rechazó, el motivo y que lo capturado se conserva. */
    @Test fun syncNoticeShowsStateAndRejectionReason() {
        var value by mutableStateOf(detail().copy(syncBadge = SyncBadge(SyncState.PENDING)))
        compose.setContent { AreteTheme { AnimalDetailContent(AnimalDetailState(false, value, onDate = day), {}, {}, {}, {}) } }
        compose.onNodeWithTag("detail-sync").assertIsDisplayed()
            .assertTextEquals("⏳ Pendiente de sincronizar: se guardó en el celular y se enviará solo cuando haya señal.")
        compose.runOnIdle { value = value.copy(syncBadge = SyncBadge(SyncState.SYNCED)) }
        compose.onNodeWithTag("detail-sync").assertTextEquals("✓ Sincronizado: el cambio ya está en el servidor.")
        compose.runOnIdle { value = value.copy(syncBadge = SyncBadge(SyncState.REJECTED, "El folio ya está en uso")) }
        compose.onNodeWithTag("detail-sync")
            .assertTextEquals("⚠ No se pudo enviar: El folio ya está en uso. Lo capturado se conserva en este celular.")
        compose.onNodeWithTag("detail-female").assertIsDisplayed()
        compose.runOnIdle { value = value.copy(syncBadge = null) }
        compose.onNodeWithTag("detail-sync").assertDoesNotExist()
    }
    // HU-34: "Pesar" solo con permiso de captura y en un animal activo y propio, fuera del modo demo.
    private fun openWeigh(value: AnimalDetail, onWeigh: ((String) -> Unit)? = {}, notice: String? = null) {
        compose.setContent { AreteTheme { AnimalDetailContent(AnimalDetailState(false, value, onDate = day), {}, {}, {}, {},
            onWeigh = onWeigh, notice = notice) } }
    }
    private fun real(animal: AnimalRecord = female, capture: Boolean = true) =
        AnimalDetail(animal, "Rancho", "Desconocida", "Desconocido", false, false, canCapture = capture)
    @Test fun weighButtonOpensWeighingForActiveOwnAnimal() {
        var weighed: String? = null
        openWeigh(real(), onWeigh = { weighed = it })
        compose.onNodeWithTag("detail-weigh").assertIsDisplayed().assertTextEquals("Pesar").performClick()
        assertEquals("a1", weighed)
    }
    @Test fun weighButtonNeedsCapturePermission() {
        openWeigh(real(capture = false))
        compose.onNodeWithTag("detail-weigh").assertDoesNotExist()
    }
    @Test fun weighButtonIsHiddenInDemo() {
        openWeigh(real().copy(isDemo = true))
        compose.onNodeWithTag("detail-weigh").assertDoesNotExist()
    }
    @Test fun weighButtonIsHiddenForSoldAnimal() {
        openWeigh(real(female.copy(situation = AnimalSituation.entries.first { it != AnimalSituation.ACTIVE })))
        compose.onNodeWithTag("detail-weigh").assertDoesNotExist()
    }
    @Test fun weighButtonIsHiddenForExternalAnimal() {
        openWeigh(real(female.copy(isExternal = true)))
        compose.onNodeWithTag("detail-weigh").assertDoesNotExist()
    }
    @Test fun weighButtonIsHiddenWithoutWeighingScreen() {
        openWeigh(real(), onWeigh = null)
        compose.onNodeWithTag("detail-weigh").assertDoesNotExist()
    }
    @Test fun weighingNoticeIsShown() {
        openWeigh(real(), notice = "Pesaje guardado.")
        compose.onNodeWithTag("detail-notice").assertIsDisplayed().assertTextEquals("Pesaje guardado.")
    }
}
