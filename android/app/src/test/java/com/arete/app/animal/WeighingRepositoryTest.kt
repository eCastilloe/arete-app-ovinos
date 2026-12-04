package com.arete.app.animal

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.WeighingApiService
import com.arete.app.data.repository.*
import com.arete.app.sync.MemoryPendingOperations
import com.arete.app.sync.userSessions
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.time.LocalDate

class WeighingRepositoryTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val id = "00000000-0000-4000-8000-000000000034"
    private val male = AnimalRecord("animal", "ranch", AnimalForm(folio = "312", sex = AnimalSex.MALE, birthDate = "01/08/2026"))
    private val female = male.copy(form = male.form.copy(sex = AnimalSex.FEMALE))
    private val history = WeightHistory(listOf(WeightPoint("d120", today, 28.0, 120)), emptyList(), null, null)
    private val server = MockWebServer().also { it.start() }
    private val dao = MemoryPendingOperations()
    private val sessions = userSessions()
    private var detail = AnimalDetail(male, "Rancho", "", "", false, false, canCapture = true)
    private var weights = AnimalWeightsRepository { history }
    private var session: suspend () -> AuthSession? = { sessions.getSession() }

    @After fun tearDown() = runCatching { server.shutdown() }.let { }

    private fun repository() = RemoteWeighingRepository(
        AnimalDetailRepository { detail }, weights,
        Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build()
            .create(WeighingApiService::class.java),
        OfflineQueue(dao, sessions, {}), { session() }, { today })

    private fun form(kg: String = "28.5", circ: String = "") = WeighingForm(WeighingType.D120, kg, "02/12/2026", circ)
    private fun created(responseId: String = id) = MockResponse().setResponseCode(201).setBody(
        """{"id":"$responseId","animal_id":"animal","fecha":"2026-12-02","tipo":"d120","peso_kg":28.5,"edad_dias":123,
            "circunferencia_testicular_cm":null,"condicion_corporal":null,"advertencias":[]}""")
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun loadNeedsRealSessionAndCapturePermission() = runBlocking {
        val context = repository().load("animal")
        assertEquals(male, context.animal)
        assertEquals(history, context.history)
        detail = detail.copy(canCapture = false)
        assertTrue(assertThrows(WeighingException::class.java) { runBlocking { repository().load("animal") } }.reloadRequired)
        detail = detail.copy(canCapture = true, animal = male.copy(situation = AnimalSituation.entries.first { it != AnimalSituation.ACTIVE }))
        assertThrows(WeighingException::class.java) { runBlocking { repository().load("animal") } }
        detail = detail.copy(animal = male)
        session = { sessions.getSession()?.copy(isDemo = true) }
        assertThrows(WeighingException::class.java) { runBlocking { repository().load("animal") } }
        Unit
    }

    @Test fun loadWorksWithoutSignalWhenHistoryFails() = runBlocking {
        weights = AnimalWeightsRepository { throw IOException("sin señal") }
        assertNull(repository().load("animal").history)
    }

    @Test fun postsTheSameBodyTheApiExpects() = runBlocking {
        server.enqueue(created())
        val repo = repository()
        assertEquals(WeighingResult.SENT, repo.save(repo.load("animal"), id, form()))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/ranchos/ranch/pesajes", sent.path)
        assertEquals(json("""{"id":"$id","animal_id":"animal","fecha":"2026-12-02","tipo":"d120","peso_kg":28.5}"""),
            json(sent.body.readUtf8()))
    }

    @Test fun maleSendsCircumferenceFemaleNever() = runBlocking {
        assertEquals(json("""{"id":"$id","animal_id":"animal","fecha":"2026-12-02","tipo":"d120","peso_kg":28.5,
            "circunferencia_testicular_cm":25.5}"""), weighingBody(id, "animal", form(circ = "25,5"), AnimalSex.MALE))
        assertFalse(weighingBody(id, "animal", form(circ = "25,5"), AnimalSex.FEMALE).has("circunferencia_testicular_cm"))
        assertFalse(weighingBody(id, "animal", form(), AnimalSex.MALE).has("circunferencia_testicular_cm"))
        detail = detail.copy(animal = female)
        server.enqueue(created())
        val repo = repository()
        repo.save(repo.load("animal"), id, form(circ = "25"))
        assertFalse(json(server.takeRequest().body.readUtf8()).has("circunferencia_testicular_cm"))
    }

    @Test fun withoutSignalQueuesSameIdAndBody() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        server.shutdown()
        assertEquals(WeighingResult.SAVED_OFFLINE, repo.save(context, id, form()))
        val queued = dao.rows.value.single()
        assertEquals("pesaje", queued.entityName)
        assertEquals("crear", queued.operationType)
        assertEquals(id, queued.entityId)
        assertEquals("ranch", queued.ranchId)
        assertEquals(weighingBody(id, "animal", form(), AnimalSex.MALE), json(queued.payload))
    }

    @Test fun serverErrorsBecomeSpanishMessages() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        fun failure(code: Int, body: String = "{\"detail\":\"x\"}"): WeighingException {
            server.enqueue(MockResponse().setResponseCode(code).setBody(body))
            return assertThrows(WeighingException::class.java) { runBlocking { repo.save(context, id, form()) } }
        }
        failure(409, "{\"detail\":\"Este animal ya tiene un pesaje de ese tipo\"}").let {
            assertEquals("Este animal ya tiene un pesaje de ese tipo.", it.explanation); assertFalse(it.reloadRequired)
        }
        failure(409, "{\"detail\":\"El animal no está disponible\"}").let {
            assertEquals("El animal ya no está disponible. Actualiza la ficha.", it.explanation); assertTrue(it.reloadRequired)
        }
        failure(403).let { assertEquals("Ya no tienes permiso para registrar pesajes.", it.explanation); assertTrue(it.reloadRequired) }
        failure(401).let { assertEquals("Tu sesión terminó. Vuelve a entrar.", it.explanation); assertTrue(it.reloadRequired) }
        failure(422).let {
            assertEquals("El servidor rechazó los datos. Revisa el peso, la fecha y la circunferencia; conservamos lo escrito.", it.explanation)
            assertFalse(it.reloadRequired)
        }
        failure(500).let {
            assertEquals("No pudimos confirmar el resultado. Actualiza la ficha antes de volver a pesar.", it.explanation)
            assertTrue(it.reloadRequired)
        }
        assertTrue(dao.rows.value.isEmpty())
    }

    // Un reintento con el mismo id después de que el servidor sí guardó: el pesaje ya está guardado.
    @Test fun duplicateIdMeansTheWeighingWasAlreadySaved() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409)
            .setBody("""{"codigo":"DUPLICADO","campo":"id","detalle":"Ya existe un pesaje con ese id"}"""))
        val repo = repository()
        assertEquals(WeighingResult.SENT, repo.save(repo.load("animal"), id, form()))
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun responseForAnotherWeighingIsNotConfirmed() = runBlocking {
        server.enqueue(created(responseId = "otro"))
        val repo = repository()
        val error = assertThrows(WeighingException::class.java) { runBlocking { repo.save(repo.load("animal"), id, form()) } }
        assertEquals("La respuesta no confirma este pesaje. Actualiza la ficha.", error.explanation)
    }

    @Test fun invalidFormNeverReachesServer() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        assertThrows(WeighingException::class.java) { runBlocking { repo.save(context, id, form(kg = "0")) } }
        assertEquals(0, server.requestCount)
    }
}
