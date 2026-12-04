package com.arete.app.breeding

import com.arete.app.birth.BirthFixtures
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.BreedingApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.UnknownHostException

/** HU-38: el empadre y el diagnóstico se guardan en la API (HU-37) y sus rechazos se explican al productor. */
class BreedingRepositoryTest {
    private val routes = mutableMapOf<String, () -> Pair<Int, String>>()
    private val requests = mutableListOf<String>()
    private val bodies = mutableMapOf<String, String>()
    private val emptied = mutableListOf<String>()
    private var canCapture = true
    private var failNetwork = false
    private var beforeWrite: suspend () -> Unit = {}
    private var afterEmpty: suspend (String) -> Unit = { emptied += it }
    private var permission: suspend () -> Boolean = { canCapture }

    private val ranch get() = RanchAccessDto("rancho-1", "Rancho de prueba", "productor", "rancho", canCapture, true, true, false)
    private val animals = listOf(BirthFixtures.mother, BirthFixtures.male, BirthFixtures.deadEwe)

    private val api: BreedingApiService by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (failNetwork) throw UnknownHostException("sin señal")
            val key = "${request.method} ${request.url.encodedPath}"
            requests += key
            request.body?.let { body -> bodies[key] = Buffer().also(body::writeTo).readUtf8() }
            val (code, body) = routes[key]?.invoke() ?: (500 to "{}")
            okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("prueba")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        Retrofit.Builder().baseUrl("https://api.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(BreedingApiService::class.java)
    }
    private var session: AuthSession? = AuthSession("a", "r", Long.MAX_VALUE, Long.MAX_VALUE, userId = "u1")
    private val repository by lazy {
        RemoteBreedingRepository({ animals }, api, { listOf(ranch) }, { permission() }, { session }, { BirthFixtures.today },
            { beforeWrite() }, { afterEmpty(it) })
    }

    private fun eventJson(id: String = "e1", female: String = "m-101", folio: String = "101", status: String = "pendiente",
                          result: String = "en_curso", ranch: String = "rancho-1") =
        """{"id":"$id","rancho_id":"$ranch","hembra_id":"$female","hembra_folio":"$folio","metodo":"MN",
           "fecha_inicio":"2026-11-10","fecha_fin":null,"prenez_estado":"$status","fpp_desde":"2027-04-02",
           "fpp_hasta":"2027-04-10","resultado":"$result"}"""

    private fun form() = BreedingForm(setOf("m-101"), BreedingMethod.NATURAL, "m-287", "", "10/11/2026", "")

    private fun <T> failure(block: suspend () -> T): BreedingException =
        try { runBlocking { block() }; fail("debía fallar"); throw AssertionError() } catch (e: BreedingException) { e }

    @Test fun loadKeepsOnlyEligibleAnimals() = runBlocking {
        val context = repository.load()
        assertEquals(listOf("101"), context.females.map { it.form.folio })
        assertEquals(listOf("287"), context.sires.map { it.form.folio })
    }

    @Test fun loadNeedsCapturePermission() {
        canCapture = false
        assertTrue(failure { repository.load() }.reloadRequired)
    }

    @Test fun demoSessionCannotBreed() {
        session = AuthSession("a", "r", Long.MAX_VALUE, Long.MAX_VALUE, isDemo = true)
        assertTrue(failure { repository.load() }.reloadRequired)
    }

    @Test fun savePostsBodyAndReturnsEvents() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 201 to "[${eventJson()}]" }
        val events = repository.save(repository.load(), form())
        assertEquals(listOf("101"), events.map { it.folio })
        val body = JsonParser.parseString(bodies["POST /ranchos/rancho-1/empadres"]).asJsonObject
        assertEquals("MN", body["metodo"].asString)
        assertEquals("m-287", body["semental_id"].asString)
        assertEquals("2026-11-10", body["fecha_inicio"].asString)
        assertFalse(body.has("semental_externo"))
        assertFalse(body.has("fecha_fin"))
        assertEquals("Parto probable: 02/04/2027 al 10/04/2027", probableBirthText(events.single()))
    }

    @Test fun invalidFormNeverReachesTheServer() = runBlocking {
        val context = repository.load()
        failure { repository.save(context, form().copy(selected = emptySet())) }
        assertTrue(requests.isEmpty())
    }

    @Test fun conflictShowsServerReason() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 409 to """{"detail":"101: ya tiene un empadre en curso"}""" }
        val error = failure { repository.save(repository.load(), form()) }
        assertEquals("101: ya tiene un empadre en curso", error.explanation)
        assertFalse(error.reloadRequired)
    }

    @Test fun forbiddenAsksToReload() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 403 to "{}" }
        assertTrue(failure { repository.save(repository.load(), form()) }.reloadRequired)
    }

    @Test fun noSignalExplainsItNeedsInternet() = runBlocking {
        val context = repository.load()
        failNetwork = true
        assertTrue(failure { repository.save(context, form()) }.explanation.startsWith("Sin señal"))
    }

    @Test fun responseMissingAFemaleIsNotConfirmed() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 201 to "[]" }
        assertTrue(failure { repository.save(repository.load(), form()) }.reloadRequired)
    }

    @Test fun ranchChangeBlocksWrite() = runBlocking {
        val context = repository.load()
        beforeWrite = { error("rancho distinto") }
        assertTrue(failure { repository.save(context, form()) }.reloadRequired)
        assertTrue(requests.isEmpty())
    }

    @Test fun openEventsOnlyListsInProgress() = runBlocking {
        routes["GET /ranchos/rancho-1/empadres"] = { 200 to "[${eventJson("e1")},${eventJson("e2", result = "parida")}]" }
        val events = repository.openEvents(repository.load())
        assertEquals(listOf("e1"), events.map { it.id })
    }

    @Test fun emptyDiagnosisCancelsAlerts() = runBlocking {
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson(status = "vacia", result = "sin_parto") }
        repository.diagnose(repository.load(), "e1", Diagnosis.EMPTY)
        assertEquals(listOf("e1"), emptied)
        assertEquals("vacia", JsonParser.parseString(bodies["PATCH /empadres/e1/diagnostico"]).asJsonObject["prenez_estado"].asString)
    }

    @Test fun pregnantDiagnosisKeepsAlerts() = runBlocking {
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson(status = "gestante") }
        val event = repository.diagnose(repository.load(), "e1", Diagnosis.PREGNANT)
        assertEquals("gestante", event.status)
        assertTrue(emptied.isEmpty())
    }

    @Test fun diagnosisConflictShowsReason() = runBlocking {
        routes["PATCH /empadres/e1/diagnostico"] = { 409 to """{"codigo":"x","detalle":"Ya tuvo parto","campo":null}""" }
        assertEquals("Ya tuvo parto", failure { repository.diagnose(repository.load(), "e1", Diagnosis.EMPTY) }.explanation)
        assertTrue(emptied.isEmpty())
    }

    @Test fun responseFromAnotherRanchIsNotConfirmed() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 201 to "[${eventJson(ranch = "otro")}]" }
        assertTrue(failure { repository.save(repository.load(), form()) }.reloadRequired)
        routes["GET /ranchos/rancho-1/empadres"] = { 200 to "[${eventJson(ranch = "otro")}]" }
        assertTrue(failure { repository.openEvents(repository.load()) }.reloadRequired)
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson(ranch = "otro", status = "vacia", result = "sin_parto") }
        assertTrue(failure { repository.diagnose(repository.load(), "e1", Diagnosis.EMPTY) }.reloadRequired)
        assertTrue(emptied.isEmpty())
    }

    @Test fun duplicateCreateResponseIsNotConfirmed() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 201 to "[${eventJson()},${eventJson()}]" }
        assertTrue(failure { repository.save(repository.load(), form()) }.reloadRequired)
    }

    @Test fun malformedWindowAfterWriteRequiresCheckingBeforeRetry() = runBlocking {
        routes["POST /ranchos/rancho-1/empadres"] = { 201 to "[${eventJson().replace("2027-04-02", "fecha desconocida")}]" }
        val error = failure { repository.save(repository.load(), form()) }
        assertTrue(error.reloadRequired)
        assertTrue(error.explanation.contains("Actualiza la lista antes"))
    }

    @Test fun diagnosisMustConfirmExpectedStatusAndFemale() = runBlocking {
        for (response in listOf(eventJson(), eventJson(female = "otra", status = "vacia", result = "sin_parto"),
            eventJson(status = "vacia", result = "en_curso"))) {
            routes["PATCH /empadres/e1/diagnostico"] = { 200 to response }
            assertTrue(failure { repository.diagnose(repository.load(), "e1", Diagnosis.EMPTY) }.reloadRequired)
        }
        assertTrue(emptied.isEmpty())
    }

    @Test fun lateResponseAfterSessionChangeIsDiscarded() = runBlocking {
        val context = repository.load()
        routes["POST /ranchos/rancho-1/empadres"] = {
            session = AuthSession("other", "refresh", Long.MAX_VALUE, Long.MAX_VALUE, userId = "u2")
            201 to "[${eventJson()}]"
        }
        assertTrue(failure { repository.save(context, form()) }.reloadRequired)
    }

    @Test fun lateDiagnosisAfterRanchChangeDoesNotCancelOtherRanchAlerts() = runBlocking {
        val context = repository.load()
        routes["PATCH /empadres/e1/diagnostico"] = {
            beforeWrite = { error("rancho distinto") }
            200 to eventJson(status = "vacia", result = "sin_parto")
        }
        assertTrue(failure { repository.diagnose(context, "e1", Diagnosis.EMPTY) }.reloadRequired)
        assertTrue(emptied.isEmpty())
    }

    @Test fun loadDiscardedWhenRanchChangesDuringRead() {
        val other = RemoteBreedingRepository({ beforeWrite = { error("rancho distinto") }; animals }, api,
            { listOf(ranch) }, { true }, { session }, beforeWrite = { beforeWrite() })
        assertTrue(failure { other.load() }.reloadRequired)
    }

    @Test fun lostResponseRequiresCheckingBeforeRetry() = runBlocking {
        val context = repository.load()
        failNetwork = true
        val error = failure { repository.save(context, form()) }
        assertTrue(error.reloadRequired)
        assertTrue(error.explanation.contains("Revisa Diagnóstico de preñez"))
    }

    @Test fun alertFailureDoesNotClaimItCancelledNotifications() = runBlocking {
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson(status = "vacia", result = "sin_parto") }
        afterEmpty = { error("almacenamiento no disponible") }
        val error = failure { repository.diagnose(repository.load(), "e1", Diagnosis.EMPTY) }
        assertTrue(error.explanation.startsWith("El diagnóstico quedó guardado"))
        assertTrue(error.reloadRequired)
    }

    @Test(expected = CancellationException::class) fun permissionCancellationIsPropagated(): Unit = runBlocking {
        permission = { throw CancellationException("pantalla cerrada") }
        repository.load()
        Unit
    }

    @Test fun aListedEventIsDiagnosedEvenIfItsFemaleIsNoLongerEligible() = runBlocking {
        // La hembra pasó a engorda: no está entre las elegibles, pero su empadre sigue abierto.
        routes["GET /ranchos/rancho-1/empadres"] = { 200 to "[${eventJson("e1", female = "engorda-1", folio = "E-1")}]" }
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson("e1", female = "engorda-1", folio = "E-1", status = "vacia", result = "sin_parto") }
        val context = repository.load()
        assertEquals(listOf("e1"), repository.openEvents(context).map { it.id })
        assertEquals("vacia", repository.diagnose(context, "e1", Diagnosis.EMPTY).status)
        assertEquals(listOf("e1"), emptied)
        // Una respuesta con otra hembra para ese mismo empadre no se acepta.
        routes["PATCH /empadres/e1/diagnostico"] = { 200 to eventJson("e1", female = "m-101", status = "vacia", result = "sin_parto") }
        assertTrue(failure { repository.diagnose(context, "e1", Diagnosis.EMPTY) }.reloadRequired)
    }

    @Test fun ranchLookupFailuresAreExplainedAndRefreshRebindsTheRanch() = runBlocking {
        var current = ranch
        var lookupFails = false
        val repo = RemoteBreedingRepository({ animals }, api,
            { if (lookupFails) throw UnknownHostException("sin señal"); listOf(current) }, { true }, { session },
            { BirthFixtures.today }, { beforeWrite() })
        lookupFails = true
        val noSignal = failure { repo.load() }
        assertTrue(noSignal.explanation.startsWith("Sin señal"))
        assertFalse(noSignal.reloadRequired)
        lookupFails = false
        val first = repo.load()
        // Otro rancho activo: "Actualizar" carga el nuevo y la pantalla vieja ya no puede escribir.
        current = current.copy(ranchId = "rancho-2", name = "Otro rancho")
        assertEquals("rancho-2", repo.load().ranchId)
        assertTrue(failure { repo.save(first, form()) }.reloadRequired)
        assertTrue(requests.none { it.startsWith("POST") })
    }
}
