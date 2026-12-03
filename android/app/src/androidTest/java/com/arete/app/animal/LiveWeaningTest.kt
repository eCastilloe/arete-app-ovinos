package com.arete.app.animal

import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.data.model.BirthDateFormat
import com.arete.app.data.model.WeaningDestination
import com.arete.app.data.model.WeaningForm
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import com.arete.app.data.repository.WeaningResult
import com.arete.app.data.repository.weaningBody
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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

/**
 * Prueba real y opt-in de HU-35: consume solamente M1 (engorda) y H2 (venta) del
 * lote QA suministrado. H1 queda lactante para la prueba manual/notificación.
 * Requiere fixtures nuevos de carga inicial, sin partos ni pesos anteriores.
 * No modifica permisos, otros animales ni la sesión previa al terminar.
 */
class LiveWeaningTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val app get() = (instrumentation.targetContext.applicationContext as AreteApplication).container

    @Test fun twoFixtureWeaningsKeepMotherLactatingUntilManualLamb() = runBlocking {
        assumeTrue("Requiere liveWeaning=true", args.getString("liveWeaning") == "true")
        require(args.getString("allowTestWrites") == "true") { "Falta autorización explícita de escritura de prueba" }
        require(BuildConfig.DEBUG && BuildConfig.API_BASE_URL.startsWith("https://") &&
            BuildConfig.API_BASE_URL == required("apiUrl"))
        val ranchId = identifier("ranchId")
        val prefix = required("fixturePrefix")
        require(prefix.matches(Regex("QA-JG-[A-Za-z0-9-]{1,20}")))
        val motherId = identifier("motherId")
        val maleId = identifier("maleId")
        val femaleId = identifier("automaticFemaleId")
        val manualId = identifier("manualFemaleId")
        require(setOf(motherId, maleId, femaleId, manualId).size == 4)
        val date = LocalDate.parse(required("testDate"))
        val evidence = File(instrumentation.targetContext.getExternalFilesDir(null), "hu35-live-evidence").apply { mkdirs() }
        val report = File(evidence, "$prefix-results.txt")
        report.appendText("HU-35: inicio de prueba real del lote $prefix.\n")
        report.appendText("Carga inicial sin parto_origen_id. No acredita RLS entre dos ranchos ni un parto registrado con foto.\n")

        val publicClient = OkHttpClient.Builder().connectTimeout(90, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS).build()
        fun retrofit(client: OkHttpClient) = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
            .client(client).addConverterFactory(GsonConverterFactory.create()).build()
        val auth = retrofit(publicClient).create(ApiService::class.java)
        val client = publicClient.newBuilder().addInterceptor(AuthInterceptor(app.tokenStorage, auth)).build()
        val api = retrofit(client).create(LiveWeaningVerificationApi::class.java)
        val previous = app.tokenStorage.getSession()
        try {
            assertTrue("El login de prueba debe funcionar", app.authRepository.login(required("producerEmail"), required("producerPassword")).isSuccess)
            val ranch = app.authRepository.getRanches().single { it.ranchId == ranchId }
            require(ranch.name == "Rancho Demo" && ranch.canCapture && ranch.canEdit)
            val sessionId = requireNotNull(app.tokenStorage.getSession()).sessionId
            val active = withTimeout(5_000) {
                app.activeRanch.context.filterNotNull().first { it.sessionId == sessionId }
            }
            if (active.ranch.ranchId != ranchId) app.activeRanch.choose(ranchId)
            withTimeout(5_000) {
                app.activeRanch.context.filterNotNull().first { it.sessionId == sessionId && it.ranch.ranchId == ranchId }
            }

            // Validar TODOS los identificadores/marcadores antes de la primera escritura.
            val mother = api.animal(motherId)
            verifyFixture(mother, motherId, "$prefix-MAD", ranchId, "H", null, prefix)
            assertEquals("lactancia", mother.text("estado_reproductivo"))
            assertEquals("vientre", mother.text("categoria"))
            val male = api.animal(maleId)
            val female = api.animal(femaleId)
            val manual = api.animal(manualId)
            listOf(Triple(male, maleId, "M1"), Triple(female, femaleId, "H2"), Triple(manual, manualId, "H1")).forEach { (record, id, suffix) ->
                verifyFixture(record, id, "$prefix-$suffix", ranchId, if (suffix == "M1") "M" else "H", motherId, prefix)
                assertEquals("El lote debe seguir sin destetar antes de ejecutar", "cria_lactante", record.text("categoria"))
                assertTrue("El fixture no debe tener pesos previos", api.weights(ranchId, id).isEmpty())
            }

            val scenarios = listOf(
                Triple(maleId, WeaningDestination.FATTENING, "17.25"),
                Triple(femaleId, WeaningDestination.SALE, "18.50")
            )
            scenarios.forEach { (id, destination, weight) ->
                val repository = app.weaningRepository
                val context = repository.load(id)
                require(context.animal.ranchId == ranchId && context.animal.form.folio.startsWith("$prefix-"))
                val weaningId = UUID.randomUUID().toString()
                val form = WeaningForm(destination, weight, date.format(BirthDateFormat))
                report.appendText("Preparado destete $weaningId para $id, destino ${destination.code}.\n")
                val result = repository.save(context, weaningId, form)
                assertEquals("Aún queda H1 lactante: no debe cerrar la lactancia de la madre", WeaningResult.SENT, result)
                val saved = api.animal(id)
                assertEquals("cordero_engorda", saved.text("categoria"))
                assertEquals(destination.code, saved.text("destino"))
                assertEquals("lactancia", api.animal(motherId).text("estado_reproductivo"))
                val weights = api.weights(ranchId, id)
                assertEquals(1, weights.size)
                assertEquals("destete", weights.single().text("tipo"))
                assertEquals(date.toString(), weights.single().text("fecha"))
                assertEquals(weight.toDouble(), weights.single().get("peso_kg").asDouble, 0.0001)

                // HU-33 rechaza un segundo destete con 409; no debe duplicar el pesaje.
                val duplicate = api.create(ranchId, weaningBody(weaningId, id, form))
                assertEquals(409, duplicate.code())
                duplicate.errorBody()?.close()
                assertEquals(weights, api.weights(ranchId, id))
                report.appendText("PASS ${destination.code}: repositorio real, categoría/destino/fecha/peso; madre lactancia; duplicado HTTP409 y un solo pesaje.\n")
            }
            assertEquals("cria_lactante", api.animal(manualId).text("categoria"))
            assertTrue(api.weights(ranchId, manualId).isEmpty())
            report.appendText("COMPLETO: M1 y H2 destetados. H1 $manualId sigue intacta para revisión manual; madre sigue lactancia.\n")
        } finally {
            app.tokenStorage.saveSession(previous)
            client.connectionPool.evictAll()
            publicClient.connectionPool.evictAll()
        }
    }

    private fun verifyFixture(row: JsonObject, id: String, folio: String, ranchId: String,
        sex: String, motherId: String?, prefix: String) {
        assertEquals(id, row.text("id"))
        assertEquals(folio, row.text("folio"))
        assertEquals(ranchId, row.text("rancho_id"))
        assertEquals(sex, row.text("sexo"))
        assertEquals(motherId, row.text("madre_id"))
        assertEquals("Prueba controlada HU-35/HU-38; lote $prefix. Datos ficticios; no usar para indicadores reales.", row.text("observaciones"))
        assertEquals("activo", row.text("situacion"))
        assertFalse(row.get("es_externo").asBoolean)
        assertFalse(row.get("nacimiento_bloqueado").asBoolean)
    }

    private fun required(name: String) = requireNotNull(args.getString(name)?.takeIf { it.isNotBlank() }) {
        "Falta argumento de prueba $name"
    }
    private fun identifier(name: String) = UUID.fromString(required(name)).toString()
    private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString
}

private interface LiveWeaningVerificationApi {
    @GET("animales/{id}") suspend fun animal(@Path("id") id: String): JsonObject
    @GET("ranchos/{ranchId}/pesajes") suspend fun weights(@Path("ranchId") ranchId: String,
        @Query("animal_id") id: String): List<JsonObject>
    @POST("ranchos/{ranchId}/destetes") suspend fun create(@Path("ranchId") ranchId: String,
        @Body body: JsonObject): Response<JsonObject>
}
