package com.arete.app.ranch

import android.graphics.Bitmap
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.espresso.Espresso
import com.arete.app.data.local.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import com.arete.app.data.model.InventorySnapshot
import com.arete.app.ui.components.RanchWorkspace
import com.arete.app.ui.screens.inventory.*
import com.arete.app.ui.theme.AreteTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Collections

class RanchSelectorTest {
    @get:Rule val compose = createComposeRule()
    private val ranches = listOf("Álamo", "Brisas", "Cerro").mapIndexed { i, name ->
        RanchAccessDto("r$i", "Rancho $name", "tecnico", "asociacion", true, true, true, false)
    }
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private var failRefresh = false
    private fun open(list: List<RanchAccessDto> = ranches, fontScale: Float = 1f): ActiveRanchRepository {
        val sessions = object : SessionStore {
            override val sessionFlow = MutableStateFlow<AuthSession?>(AuthSession("test", "test", Long.MAX_VALUE, Long.MAX_VALUE,
                userId = "test", ranches = list, activeRanchId = list.firstOrNull()?.ranchId))
            override suspend fun saveSession(session: AuthSession?) { sessionFlow.value = session }
            override suspend fun compareAndSet(expected: AuthSession?, replacement: AuthSession?): Boolean = synchronized(this) {
                if (sessionFlow.value != expected) false else { sessionFlow.value = replacement; true }
            }
        }
        val active = ActiveRanchRepository(sessions, { if (failRefresh) throw IOException("sin red") })
        val inventory = scopedInventory(active) { scope -> InventoryRepository {
            val ranch = scope.ranches().single()
            requests += ranch.ranchId
            InventorySnapshot(ranch.ranchId, ranch.name, emptyList())
        } }
        compose.setContent {
          CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            AreteTheme {
                val context by active.context.collectAsState(initial = null)
                RanchWorkspace(true, context, active::choose) {
                    var home by rememberSaveable { mutableStateOf(false) }
                    val store = remember { ViewModelStore() }
                    val model = remember { InventoryViewModel(inventory).also { store.put("inventory", it) } }
                    DisposableEffect(Unit) { onDispose { store.clear() } }
                    if (home) Text("Inicio de prueba") else InventoryScreen(onHome = { home = true }, viewModel = model)
                }
            }
          }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Datos consultados del rancho").fetchSemanticsNodes().isNotEmpty() }
        return active
    }

    @Test fun searchEmptyCancelChangeReloadAndReturnFromHome() {
        val active = open()
        compose.onNodeWithTag("active-ranch-name").assertTextEquals("Rancho Álamo")
        compose.onNodeWithText("Cambiar rancho").assertHeightIsAtLeast(56.dp).performClick()
        for (id in 0..2) compose.onNodeWithTag("ranch-option-r$id").assertExists()
        capture("selector-tres-ranchos")
        compose.onNodeWithText("Buscar rancho").performTextInput("inexistente")
        compose.onNodeWithText("No hay ranchos con ese nombre.").assertExists()
        capture("busqueda-sin-resultados")
        compose.onNodeWithText("Buscar rancho").performTextReplacement("alamo")
        compose.onNodeWithTag("ranch-option-r0").assertExists()
        compose.onNodeWithTag("ranch-option-r1").assertDoesNotExist()
        Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Cancelar").performClick()
        assertEquals("r0", runBlocking { active.requireCurrent().ranch.ranchId })
        compose.onNodeWithText("Inicio").performClick()
        compose.onNodeWithText("Inicio de prueba").assertExists()
        compose.onNodeWithText("Cambiar rancho").performClick()
        compose.onNodeWithText("Buscar rancho").performTextReplacement("BRISAS")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("ranch-option-r1").performClick()
        compose.onNodeWithText("Usar este rancho").assertHeightIsAtLeast(56.dp).performClick()
        compose.waitUntil(10_000) { requests.contains("r1") }
        compose.onNodeWithTag("active-ranch-name").assertTextEquals("Rancho Brisas")
        compose.onNodeWithText("Inicio de prueba").assertDoesNotExist()
        compose.onNodeWithText("Datos consultados del rancho").assertExists()
        capture("inventario-rancho-brisas")
    }

    @Test fun oneProducerAndSingleNameHideSelector() {
        open(listOf(ranches.first().copy(role = "productor")))
        compose.onNodeWithText("Cambiar rancho").assertDoesNotExist()
        compose.onNodeWithTag("active-ranch-name").assertTextEquals("Rancho Álamo")
        compose.onNodeWithText("Inicio").performClick()
        compose.onNodeWithTag("active-ranch-name").assertIsDisplayed()
    }

    @Test fun networkErrorKeepsPreviousContextAndAllowsRetry() {
        val active = open()
        failRefresh = true
        compose.onNodeWithText("Cambiar rancho").performClick()
        compose.onNodeWithTag("ranch-option-r2").performClick()
        compose.onNodeWithText("Usar este rancho").performClick()
        compose.onNodeWithText("No se pudo cambiar. Revisa tu conexión y tu acceso al rancho e inténtalo de nuevo.").assertExists()
        assertEquals("r0", runBlocking { active.requireCurrent().ranch.ranchId })
        failRefresh = false
        compose.onNodeWithText("Usar este rancho").performClick()
        compose.waitUntil(10_000) { requests.contains("r2") }
        compose.onNodeWithTag("active-ranch-name").assertTextEquals("Rancho Cerro")
    }

    @Test fun largeTextStillAllowsSearchSelectionAndConfirmation() {
        open(fontScale = 1.5f)
        compose.onNodeWithText("Cambiar rancho").performClick()
        compose.onNodeWithText("Buscar rancho").performScrollTo().performTextInput("Cerro")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("ranch-option-r2").performScrollTo().performClick()
        compose.onNodeWithText("Usar este rancho").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { requests.contains("r2") }
        compose.onNodeWithTag("active-ranch-name").assertTextEquals("Rancho Cerro")
        capture("texto-grande-rancho-cerro")
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.uiAutomation.waitForIdle(500, 5_000)
        android.os.SystemClock.sleep(300) // Esperar al último frame del diálogo/teclado antes de la evidencia.
        val directory = File(inst.targetContext.getExternalFilesDir(null), "hu14-evidence").apply { mkdirs() }
        val bitmap = requireNotNull(inst.uiAutomation.takeScreenshot())
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }
}
