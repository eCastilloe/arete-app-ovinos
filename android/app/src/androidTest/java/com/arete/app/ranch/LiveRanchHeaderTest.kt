package com.arete.app.ranch

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in, solo login y consultas. No crea ranchos, usuarios, animales ni membresías. */
class LiveRanchHeaderTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun actualSingleRanchAccountsKeepHeaderAcrossInventoryHomeAndRecreation() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("liveRanch") == "true")
        require(BuildConfig.API_BASE_URL.startsWith("https://") && BuildConfig.API_BASE_URL == args.getString("apiUrl"))
        val app = (inst.targetContext.applicationContext as AreteApplication).container
        try {
            for (account in listOf("producer", "worker")) {
                val ranch = runBlocking {
                    app.authRepository.logout()
                    app.authRepository.login(requireNotNull(args.getString(account + "Email")), requireNotNull(args.getString(account + "Password"))).getOrThrow()
                    app.activeRanch.requireCurrent().also { require(it.ranches.size == 1) }
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    waitInventory()
                    compose.onNodeWithTag("active-ranch-name").assertTextEquals(ranch.ranch.name)
                    compose.onNodeWithText("Cambiar rancho").assertDoesNotExist()
                    compose.onNodeWithText("Inicio").performClick()
                    compose.onNodeWithText("Leer arete").assertIsDisplayed()
                    compose.onNodeWithTag("active-ranch-name").assertTextEquals(ranch.ranch.name)
                    scenario.recreate()
                    compose.onNodeWithTag("active-ranch-name").assertTextEquals(ranch.ranch.name)
                    assertEquals(ranch.key, runBlocking { app.activeRanch.requireCurrent().key })
                }
            }
        } finally { runBlocking { app.authRepository.logout() } }
    }
    private fun waitInventory() {
        compose.waitUntil(130_000) { compose.onAllNodesWithText("Datos consultados del rancho").fetchSemanticsNodes().isNotEmpty() }
    }
}
