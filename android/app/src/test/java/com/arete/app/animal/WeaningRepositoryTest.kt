package com.arete.app.animal

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.WeaningApiService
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

class WeaningRepositoryTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val id = "00000000-0000-4000-8000-000000000035"
    private val lamb = AnimalRecord("animal", "ranch", AnimalForm(folio = "C-1", sex = AnimalSex.FEMALE,
        category = AnimalCategory.SUCKLING, birthDate = "01/09/2026"))
    private val server = MockWebServer().also { it.start() }
    private val dao = MemoryPendingOperations()
    private val sessions = userSessions()
    private var detail = AnimalDetail(lamb, "Rancho", "", "", false, false, canCapture = true)
    private var session: suspend () -> AuthSession? = { sessions.getSession() }
    private var beforeWrite: suspend () -> Unit = {}
    private var pending = false
    private val dismissed = mutableListOf<String>()
    private var dismissalFails = false

    @After fun tearDown() = runCatching { server.shutdown() }.let { }

    private fun repository() = RemoteWeaningRepository(
        AnimalDetailRepository { detail },
        Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build()
            .create(WeaningApiService::class.java),
        OfflineQueue(dao, sessions, {}), { session() }, { today }, { beforeWrite() },
        { _, _ -> pending }, { if (dismissalFails) error("Sin servicio de avisos"); dismissed += it })

    private fun form() = WeaningForm(WeaningDestination.REPLACEMENT, "18,5", "02/12/2026")
    private fun created(maintenance: Boolean = false, responseId: String = id) = MockResponse().setResponseCode(201).setBody(
        """{"id":"$responseId","cria_id":"animal","madre_id":"m","fecha":"2026-12-02","destino":"recria_reemplazo","peso_kg":18.5,
            "pesaje_id":"p","categoria_cria":"cordera_recria","madre_en_mantenimiento":$maintenance}""")
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun loadNeedsRealSessionPermissionAndALambInSuckling() = runBlocking {
        assertEquals(lamb, repository().load("animal").animal)
        detail = detail.copy(canCapture = false)
        assertTrue(assertThrows(WeaningException::class.java) { runBlocking { repository().load("animal") } }.reloadRequired)
        detail = detail.copy(canCapture = true, animal = lamb.copy(form = lamb.form.copy(category = AnimalCategory.FATTENING)))
        assertThrows(WeaningException::class.java) { runBlocking { repository().load("animal") } }
        detail = detail.copy(animal = lamb.copy(situation = AnimalSituation.SOLD))
        assertThrows(WeaningException::class.java) { runBlocking { repository().load("animal") } }
        detail = detail.copy(animal = lamb)
        session = { sessions.getSession()?.copy(isDemo = true) }
        assertThrows(WeaningException::class.java) { runBlocking { repository().load("animal") } }
        Unit
    }

    @Test fun postsTheBodyTheApiExpects() = runBlocking {
        server.enqueue(created())
        val repo = repository()
        assertEquals(WeaningResult.SENT, repo.save(repo.load("animal"), id, form()))
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/ranchos/ranch/destetes", sent.path)
        assertEquals(json("""{"id":"$id","cria_id":"animal","fecha":"2026-12-02","peso_kg":18.5,"destino":"recria_reemplazo"}"""),
            json(sent.body.readUtf8()))
    }

    @Test fun motherInMaintenanceIsReported() = runBlocking {
        server.enqueue(created(maintenance = true))
        val repo = repository()
        assertEquals(WeaningResult.SENT_MOTHER_MAINTENANCE, repo.save(repo.load("animal"), id, form()))
        assertEquals(listOf("animal"), dismissed)
    }

    @Test fun notificationFailureNeverTurnsAConfirmedSaveIntoARetry() = runBlocking {
        dismissalFails = true
        server.enqueue(created())
        val repo = repository()
        assertEquals(WeaningResult.SENT, repo.save(repo.load("animal"), id, form()))
        assertEquals(1, server.requestCount)
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun withoutSignalQueuesSameIdAndBody() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        server.shutdown()
        assertEquals(WeaningResult.SAVED_OFFLINE, repo.save(context, id, form()))
        val queued = dao.rows.value.single()
        assertEquals("destete", queued.entityName)
        assertEquals("crear", queued.operationType)
        assertEquals(id, queued.entityId)
        assertEquals("ranch", queued.ranchId)
        assertEquals(weaningBody(id, "animal", form()), json(queued.payload))
    }

    @Test fun anExistingIdDoesNotProveWhichAnimalAndBodyWereSaved() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"detail":"Ya existe un destete con ese id"}"""))
        val repo = repository()
        val context = repo.load("animal")
        assertTrue(assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }.reloadRequired)
        assertTrue(dismissed.isEmpty())
    }

    @Test fun conflictsAndRejectionsExplainThemselves() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"detail":"Esta cría ya fue destetada"}"""))
        assertTrue(assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }.reloadRequired)
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"detail":"x"}"""))
        assertFalse(assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }.reloadRequired)
    }

    @Test fun invalidFormIsNeverSent() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form().copy(weightKg = "0")) } }
        assertEquals(0, server.requestCount)
    }

    @Test fun aPendingWeaningCannotBeCapturedTwice() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        pending = true
        assertThrows(WeaningException::class.java) { runBlocking { repo.load("animal") } }
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }
        assertEquals(0, server.requestCount)
    }

    @Test fun aRanchOrSessionChangePreventsWritingAndQueuing() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        beforeWrite = { throw RanchChangedException() }
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }
        beforeWrite = {}
        session = { sessions.getSession()?.copy(sessionId = "otra-sesion") }
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }
        assertEquals(0, server.requestCount)
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun aSessionChangedDuringTheRequestDoesNotAcceptItsResult() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                session = { sessions.getSession()?.copy(sessionId = "nueva-sesion") }
                return created()
            }
        }
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }
        assertTrue(dismissed.isEmpty())
    }

    @Test fun rejectionsAndUnconfirmedResponsesNeverBecomeOfflineSuccess() = runBlocking {
        val repo = repository()
        val context = repo.load("animal")
        listOf(401, 403, 404, 500).forEach { code ->
            server.enqueue(MockResponse().setResponseCode(code).setBody("{}"))
            assertTrue(assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }.reloadRequired)
        }
        server.enqueue(created(responseId = "otro-id"))
        assertThrows(WeaningException::class.java) { runBlocking { repo.save(context, id, form()) } }
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(dismissed.isEmpty())
    }
}
