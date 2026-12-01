package com.arete.app.animal

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.MainActivity
import com.arete.app.data.model.*
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import com.arete.app.data.remote.DischargeRequest
import com.arete.app.data.remote.DischargeResponse
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Explicit opt-in: creates three fictitious animals/weights and logically discharges them.
 * Never changes existing livestock, memberships, credentials or records in another ranch.
 * Runtime credentials are not written to screenshots, reports or source control.
 */
class LiveAnimalDischargeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val app get() = (inst.targetContext.applicationContext as AreteApplication).container
    private val evidence get() = File(inst.targetContext.getExternalFilesDir(null), "hu22-live-evidence").apply { mkdirs() }

    @Test fun realDischargesPreserveRecordsWeightsAndRejectWorker() {
        assumeTrue("Requires liveAnimalDischarge=true", args.getString("liveAnimalDischarge") == "true")
        require(args.getString("allowTestWrites") == "true") { "Explicit permission for Demo test writes is required" }
        require(BuildConfig.DEBUG && BuildConfig.API_BASE_URL.startsWith("https://") &&
            BuildConfig.API_BASE_URL == args.getString("apiUrl"))
        val ranchId = UUID.fromString(requireNotNull(args.getString("ranchId"))).toString()
        val date = LocalDate.parse(requireNotNull(args.getString("testDate")))
        val runId = UUID.randomUUID().toString().take(8)
        val report = File(evidence, "results-$runId.txt")
        report.writeText("HU-22 live verification; fictitious animals only; run $runId\n")
        report.appendText("404 isolation between two real ranches: NOT TESTED (no second-ranch fixture).\n")

        // Reuse the app's refresh interceptor, with no HTTP body/header logging in this test client.
        val publicClient = OkHttpClient.Builder().connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
        fun retrofit(client: OkHttpClient) = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
            .client(client).addConverterFactory(GsonConverterFactory.create()).build()
        val auth = retrofit(publicClient).create(ApiService::class.java)
        val client = publicClient.newBuilder().addInterceptor(AuthInterceptor(app.tokenStorage, auth)).build()
        val api = retrofit(client).create(LiveDischargeVerificationApi::class.java)
        val previousSession = runBlocking { app.tokenStorage.getSession() }

        try {
            // Check both supplied memberships before creating any fixture.
            login("worker", ranchId, canEdit = false)
            login("producer", ranchId, canEdit = true)
            val editor = app.animalEditorRepository
            val context = runBlocking { editor.loadEditor(null) }
            require(context.ranchId == ranchId && context.ranchName == "Rancho Demo" && !context.isDemo)
            val breed = context.breeds.firstOrNull { it == "Dorper" } ?: context.breeds.first()
            val fixtures = DischargeType.entries.mapIndexed { index, type ->
                val animal = runBlocking {
                    editor.save(null, AnimalForm(folio = "PRUEBA-HU22-$runId-${index + 1}",
                        clientId = UUID.randomUUID().toString(),
                        breed = breed, color = "Blanco de prueba HU22", sex = AnimalSex.FEMALE,
                        category = AnimalCategory.EWE, reason = EntryReason.INITIAL_REGISTRATION,
                        birthDate = date.minusYears(2).format(BirthDateFormat),
                        notes = "Animal ficticio HU22; prueba autorizada, no representa ganado real."), null)
                }
                require(animal.ranchId == ranchId && animal.form.folio.startsWith("PRUEBA-HU22-$runId-"))
                report.appendText("Created fixture ${type.code}: ${animal.id}, ${animal.form.folio}\n")
                val weightId = UUID.randomUUID().toString()
                val weightKg = 41.0 + index
                val weight = runBlocking { api.createWeight(ranchId, JsonObject().apply {
                    addProperty("id", weightId); addProperty("animal_id", animal.id)
                    addProperty("fecha", date.toString()); addProperty("tipo", "control"); addProperty("peso_kg", weightKg)
                }) }
                assertEquals("Creating the fixture's control weight", 201, weight.code())
                assertEquals(weightId, requireNotNull(weight.body()).get("id").asString)
                val before = runBlocking { api.weights(ranchId, animal.id) }
                assertEquals(1, before.size)
                assertEquals(weightId, before.single().get("id").asString)
                assertEquals(weightKg, before.single().get("peso_kg").asDouble, 0.001)
                Fixture(animal, type, weightKg, before)
            }

            // This negative request targets only our new active fixture, never an existing animal.
            login("worker", ranchId, canEdit = false)
            val first = fixtures.first()
            val denied = runBlocking { api.discharge(first.animal.id, DischargeRequest(
                UUID.randomUUID().toString(), "venta", date.toString(), observaciones = "Prueba HU22 de permiso denegado")) }
            assertEquals("Worker without edit permission", 403, denied.code())
            denied.errorBody()?.close()
            assertEquals(AnimalSituation.ACTIVE,
                runBlocking { app.animalApiService.animal(first.animal.id).toRecord() }.situation)
            ActivityScenario.launch(MainActivity::class.java).use {
                openFixture(first.animal)
                waitTag("detail-female")
                compose.onNodeWithTag("open-discharge").assertDoesNotExist()
                compose.onNodeWithTag("detail-edit").assertDoesNotExist()
                capture("$runId-worker-no-edit")
            }
            report.appendText("PASS worker: real HTTP 403; active animal unchanged; UI hides editing and discharge.\n")

            login("producer", ranchId, canEdit = true)
            fixtures.forEach { fixture ->
                ActivityScenario.launch(MainActivity::class.java).use {
                    openFixture(fixture.animal)
                    waitTag("open-discharge")
                    compose.onNodeWithTag("open-discharge").performScrollTo().performClick()
                    waitTag("discharge-type-${fixture.type.name}")
                    compose.onNodeWithTag("discharge-type-${fixture.type.name}").performScrollTo().performClick()
                    input("date", date.format(BirthDateFormat))
                    input("cause", "Prueba ficticia HU22 de ${fixture.type.label.lowercase()}")
                    input("notes", "Solo fixture $runId; no representa ganado real.")
                    compose.onNodeWithTag("discharge-review").performScrollTo().performClick()
                    waitTag("discharge-confirm")
                    compose.onNodeWithText("El animal saldrá del inventario activo. Su ficha, pesajes e historial se conservan y podrás consultarlos en Bajas.").assertExists()
                    capture("$runId-${fixture.type.code}-confirmation")
                    compose.onNodeWithText("Cancelar", useUnmergedTree = true).performClick()
                    compose.onNodeWithTag("discharge-confirm").assertDoesNotExist()
                    assertEquals(AnimalSituation.ACTIVE,
                        runBlocking { app.animalApiService.animal(fixture.animal.id).toRecord() }.situation)
                    assertEquals(fixture.weightsBefore, runBlocking { api.weights(ranchId, fixture.animal.id) })
                    report.appendText("PASS ${fixture.type.code}: cancel keeps active animal and its control weight.\n")

                    compose.onNodeWithTag("discharge-review").performScrollTo().performClick()
                    compose.onNodeWithTag("discharge-confirm").performClick()
                    waitTag("inventory-search")
                    search(fixture.animal.form.folio)
                    compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("inventory-empty"))
                    compose.onNodeWithTag("inventory-empty").assertIsDisplayed()
                    compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("show-discharged"))
                    compose.onNodeWithTag("show-discharged").performClick()
                    compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("open-${fixture.animal.id}"))
                    compose.onNodeWithTag("animal-${fixture.animal.id}").assertExists()
                    capture("$runId-${fixture.type.code}-bajas")
                    compose.onNodeWithTag("open-${fixture.animal.id}").performClick()
                    waitTag("detail-female")
                    compose.onNodeWithText(fixture.type.situation.label).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("open-discharge").assertDoesNotExist()
                    compose.onNodeWithText("${fixture.weightKg} kg").performScrollTo().assertIsDisplayed()
                    capture("$runId-${fixture.type.code}-preserved-weight")
                    compose.onNodeWithTag("detail-home").performScrollTo().performClick()
                    compose.onNodeWithText("Leer arete").assertIsDisplayed()
                    capture("$runId-${fixture.type.code}-home")
                }
                runBlocking {
                    val saved = app.animalApiService.animal(fixture.animal.id).toRecord()
                    assertEquals(ranchId, saved.ranchId)
                    assertEquals(fixture.animal.form.folio, saved.form.folio)
                    assertEquals(fixture.type.situation, saved.situation)
                    assertEquals(fixture.weightKg, requireNotNull(saved.lastWeightKg), 0.001)
                    assertEquals(fixture.weightsBefore, api.weights(ranchId, fixture.animal.id))
                    assertFalse(inventoryIds(ranchId, "activo").contains(fixture.animal.id))
                    assertTrue(inventoryIds(ranchId, "bajas").contains(fixture.animal.id))
                    val duplicate = api.discharge(fixture.animal.id, DischargeRequest(UUID.randomUUID().toString(),
                        fixture.type.code, date.toString(), "Segunda baja ficticia HU22, debe rechazarse"))
                    assertEquals("Second discharge must be rejected", 409, duplicate.code())
                    duplicate.errorBody()?.close()
                    assertEquals(fixture.type.situation, app.animalApiService.animal(fixture.animal.id).toRecord().situation)
                    assertEquals(fixture.weightsBefore, api.weights(ranchId, fixture.animal.id))
                }
                report.appendText("PASS ${fixture.type.code}: UI confirm, absent from active, present in Bajas; same ficha/weight; duplicate HTTP 409; Inicio.\n")
            }
            report.appendText("COMPLETE: 3 real logical discharges on this run's fictitious animals; no physical deletes.\n")
        } finally {
            // Keep the operator's previous local session; never persist runtime credentials.
            runBlocking { app.tokenStorage.saveSession(previousSession) }
            client.connectionPool.evictAll()
            publicClient.connectionPool.evictAll()
        }
    }

    private fun login(account: String, ranchId: String, canEdit: Boolean) = runBlocking {
        app.authRepository.logout()
        app.authRepository.login(requireNotNull(args.getString("${account}Email")),
            requireNotNull(args.getString("${account}Password"))).getOrThrow()
        val ranch = app.authRepository.getRanches().single { it.ranchId == ranchId }
        require(ranch.name == "Rancho Demo" && ranch.canEdit == canEdit)
        if (canEdit) require(ranch.canCapture)
        app.activeRanch.choose(ranchId)
        require(app.activeRanch.requireCurrent().ranch.let { it.ranchId == ranchId && it.name == "Rancho Demo" })
    }

    private suspend fun inventoryIds(ranchId: String, situation: String): Set<String> {
        val ids = mutableSetOf<String>()
        var page = 1
        do {
            val result = app.apiService.getInventory(ranchId, situation, 1000, page)
            assertEquals(ranchId, result.ranchId)
            assertEquals(page, result.page)
            result.items.forEach { assertEquals(ranchId, it.ranchId); assertTrue(ids.add(it.id)) }
            if (ids.size >= result.total) return ids
            check(result.items.isNotEmpty() && page < 100) { "Incomplete fixture inventory response" }
            page++
        } while (true)
    }

    private fun openFixture(animal: AnimalRecord) {
        waitTag("inventory-search")
        search(animal.form.folio)
        compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("open-${animal.id}"))
        compose.onNodeWithTag("open-${animal.id}").performClick()
    }

    private fun search(folio: String) {
        compose.onNodeWithTag("inventory-list").performScrollToNode(hasTestTag("inventory-search"))
        compose.onNodeWithTag("inventory-search").performTextReplacement(folio)
        compose.onNodeWithTag("inventory-search").performImeAction()
    }

    private fun input(key: String, value: String) {
        compose.onNodeWithTag("discharge-$key").performScrollTo().performTextReplacement(value)
        compose.onNodeWithTag("discharge-$key").performImeAction()
    }

    private fun waitTag(tag: String) = compose.waitUntil(130_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        inst.uiAutomation.waitForIdle(500, 5000)
        val bitmap = requireNotNull(inst.uiAutomation.takeScreenshot())
        try { File(evidence, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }

    private data class Fixture(val animal: AnimalRecord, val type: DischargeType,
        val weightKg: Double, val weightsBefore: List<JsonObject>)
}

/** Test-only access to existing HU-21/HU-33 contracts. No endpoint is added to the app. */
internal interface LiveDischargeVerificationApi {
    @POST("ranchos/{ranchId}/pesajes")
    suspend fun createWeight(@Path("ranchId") ranchId: String, @Body body: JsonObject): Response<JsonObject>
    @GET("ranchos/{ranchId}/pesajes")
    suspend fun weights(@Path("ranchId") ranchId: String, @Query("animal_id") animalId: String): List<JsonObject>
    @POST("animales/{animalId}/baja")
    suspend fun discharge(@Path("animalId") animalId: String, @Body body: DischargeRequest): Response<DischargeResponse>
}
