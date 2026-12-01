package com.arete.app.team

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.MainActivity
import com.arete.app.data.model.RanchAction
import com.arete.app.data.repository.RanchAccessDeniedException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Opt-in live GETs only: never creates accounts or changes shared permissions. */
class LiveTeamTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun producerReadsTeamAndOpensThreePermissionForm() = verify("producer")
    @Test fun workerCannotManageTeamLocallyOrOnServer() = verify("worker")

    private fun verify(account: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("liveTeam") == "true")
        require(BuildConfig.API_BASE_URL == args.getString("apiUrl") && BuildConfig.API_BASE_URL.startsWith("https://"))
        val app = (inst.targetContext.applicationContext as AreteApplication).container
        runBlocking {
            app.authRepository.logout()
            app.authRepository.login(requireNotNull(args.getString(account + "Email")), requireNotNull(args.getString(account + "Password"))).getOrThrow()
            require(app.authRepository.getRanches().first().let { it.ranchId == args.getString("ranchId") && it.name == "Rancho Demo" })
        }
        try {
            runBlocking {
                app.teamRepository.refreshAccess()
                assertEquals(account == "producer", app.teamRepository.currentAccess().allows(RanchAction.MANAGE_TEAM))
                if (account == "producer") assertFalse(app.teamRepository.loadTeam().isDemo)
                else {
                    try { app.teamRepository.loadTeam(); fail("Worker entered team") } catch (_: RanchAccessDeniedException) { }
                    // A direct authenticated GET bypasses the UI guard to verify backend authorization.
                    val token = requireNotNull(app.tokenStorage.getSession()).accessToken
                    val client = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()
                    try {
                        val request = Request.Builder().url(BuildConfig.API_BASE_URL + "ranchos/" + args.getString("ranchId") + "/encargados")
                            .header("Authorization", "Bearer $token").build()
                        client.newCall(request).execute().use { assertEquals(403, it.code) }
                    } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitTag("inventory-search")
                compose.onNodeWithText("Inicio", substring = false).performClick()
                compose.onNodeWithText("Leer arete", substring = false).assertIsDisplayed()
                compose.onNodeWithTag("demo-role").assertDoesNotExist()
                if (account == "producer") {
                    waitTag("action-team")
                    compose.onNodeWithTag("action-team").performScrollTo().performClick()
                    waitTag("team-add")
                    compose.onNodeWithTag("team-add").performScrollTo().performClick()
                    compose.onNodeWithTag("team-permission-read").assertDoesNotExist()
                    compose.onNodeWithTag("team-permission-capture").performScrollTo().assertIsOn()
                    compose.onNodeWithTag("team-permission-edit").assertIsOff()
                    compose.onNodeWithTag("team-permission-export").performScrollTo().assertIsOff()
                    capture("real-producer-permissions")
                    compose.onNodeWithTag("team-back").performClick()
                    compose.onNodeWithTag("team-back").performClick()
                    compose.onNodeWithText("Leer arete", substring = false).assertIsDisplayed()
                } else {
                    compose.onNodeWithTag("action-team").assertDoesNotExist()
                    capture("real-worker-home")
                }
            }
        } finally { runBlocking { app.authRepository.logout() } }
    }
    private fun waitTag(tag: String) = compose.waitUntil(130_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun capture(name: String) {
        compose.waitForIdle()
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.uiAutomation.waitForIdle(500, 5000)
        val dir = File(inst.targetContext.getExternalFilesDir(null), "hu12-evidence").apply { mkdirs() }
        val bitmap = requireNotNull(inst.uiAutomation.takeScreenshot())
        try { File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }
}
