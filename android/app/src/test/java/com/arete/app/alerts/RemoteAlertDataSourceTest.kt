package com.arete.app.alerts

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class RemoteAlertDataSourceTest {
    private val server = MockWebServer()
    private val zone = ZoneId.of("America/Mexico_City")
    private var available = true
    private var forbidden = false
    private val paths = mutableListOf<String>()

    private val births = """[{"evento_id":"ev-1","hembra_id":"h-1","folio":"H-12","metodo":"MN",
        "fpp_desde":"2026-11-26","fpp_hasta":"2026-11-30","dias_para_inicio":7,"alerta":"programado"}]"""
    private val lambs = """{"rancho_id":"r1","rancho_nombre":"Rancho","puede_editar":true,"total":3,"pagina":1,"tamano":1000,"items":[
        {"id":"c-1","rancho_id":"r1","folio":"C-1","categoria":"cria_lactante","situacion":"activo","fecha_nacimiento":"2026-09-20","es_externo":false},
        {"id":"c-2","rancho_id":"r1","folio":"C-2","categoria":"cria_lactante","situacion":"activo","fecha_nacimiento":null,"es_externo":false},
        {"id":"c-3","rancho_id":"r1","folio":"C-3","categoria":"cria_lactante","situacion":"activo","fecha_nacimiento":"2026-09-01","es_externo":true}]}"""
    // Respuesta de GET /ranchos/{id}/parametros (#53): el rancho está configurado a 60 días.
    private var parameters = """{"rancho_id":"r1","zona_horaria":"America/Mexico_City","dias_gestacion":150,
        "ventana_parto_dias":2,"aviso_parto_dias_antes":7,"dias_alerta_destete":60,"horas_gracia_sync":48,
        "intervalo_min_partos":120}"""

    private class MemoryCache : AlertInputCache {
        val rows = mutableMapOf<String, String>()
        override fun save(userId: String, input: AlertInput) { rows["$userId:${input.ranchId}"] = AlertInputJson.encode(input) }
        override fun load(userId: String, ranchId: String) = rows["$userId:$ranchId"]?.let(AlertInputJson::decode)
    }
    private val cache = MemoryCache()

    private class Presenter : AlertPresenter {
        val shown = mutableListOf<Alert>()
        override fun show(alert: Alert) = shown.add(alert)
        override fun cancel(key: String) { shown.removeAll { it.key == key } }
    }
    private class Shown : ShownAlertStore {
        var rows = emptyMap<String, LocalDate>()
        override fun shown() = rows
        override fun replace(shown: Map<String, LocalDate>) { rows = shown }
    }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                if (!available) return MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START)
                if (forbidden) return MockResponse().setResponseCode(403).setBody("{\"detail\":\"Sin acceso\"}")
                return MockResponse().setResponseCode(200).setBody(when {
                    path.startsWith("/ranchos/r1/partos-esperados") -> births
                    path.startsWith("/ranchos/r1/animales") -> lambs
                    path == "/ranchos/r1/parametros" -> parameters
                    else -> return MockResponse().setResponseCode(404)
                })
            }
        }
        server.start()
    }
    @After fun tearDown() = server.shutdown()

    private var queuedWeanings = emptySet<String>()

    private fun source(scope: AlertScope? = AlertScope("user-1", "r1")) = RemoteAlertDataSource({ scope },
        Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create()).build()
            .create(AlertApiService::class.java), cache, { userId, ranchId ->
                if (userId == "user-1" && ranchId == "r1") queuedWeanings else emptySet() })

    @Test fun aWeaningStillInThePhoneQueueDoesNotBringItsNoticeBack() = runBlocking {
        // HU-35: el destete se guardó sin señal. Con red, la API todavía reporta la cría como
        // lactante hasta que la cola se envía; el aviso no debe volver a salir.
        queuedWeanings = setOf("c-1")
        assertTrue(source().load()!!.lambs.isEmpty())
        val runner = AlertRunner(source(), Shown(), Presenter())
        assertTrue(runner.run(at(19)).none { it.type == AlertType.WEANING_DUE })
        // Lo mismo con la copia guardada, sin señal.
        available = false
        assertTrue(source().load()!!.lambs.isEmpty())
        // Ya enviada la cola, la API manda; la cría vuelve a contar si sigue lactante.
        available = true
        queuedWeanings = emptySet()
        assertEquals(listOf("c-1"), source().load()!!.lambs.map { it.lambId })
    }

    private fun at(day: Int, month: Int = 11) = ZonedDateTime.of(2026, month, day, 8, 0, 0, 0, zone).toInstant()

    @Test fun emptyDiagnosisCannotReappearFromOfflineSnapshot() = runBlocking {
        val input = source().load()!!
        cache.save("other-user", input)
        cache.save("user-1", input.copy(ranchId = "r2"))
        val presenter = Presenter()
        val runner = AlertRunner(source(), Shown(), presenter)
        runner.run(at(1, 12))
        assertTrue(presenter.shown.any { it.sourceId == "ev-1" })
        runner.cancelForBirth("ev-1") { cache.removeBirth("user-1", "r1", "ev-1") }
        available = false
        runner.run(at(2, 12))
        assertTrue(presenter.shown.none { it.sourceId == "ev-1" })
        assertTrue(cache.load("user-1", "r1")!!.births.isEmpty())
        assertEquals(1, cache.load("user-1", "r1")!!.lambs.size)
        assertEquals(1, cache.load("other-user", "r1")!!.births.size)
        assertEquals(1, cache.load("user-1", "r2")!!.births.size)
    }

    @Test fun readsBirthWindowsSucklingLambsAndRanchSettings() = runBlocking {
        val input = source().load()!!
        assertEquals("r1", input.ranchId)
        assertEquals(listOf(ExpectedBirth("ev-1", "h-1", "H-12", LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 30))), input.births)
        // Sin fecha de nacimiento o externa no hay aviso posible.
        assertEquals(listOf("C-1"), input.lambs.map { it.folio })
        assertTrue(input.lambs.single().isActive)
        // Los parámetros salen de una sola llamada a /parametros, no del pull del rancho.
        assertEquals(60, input.settings.weaningDays)
        assertEquals(7, input.settings.noticeDaysBeforeBirth)
        assertEquals(zone, input.zone)
        assertTrue(paths.any { it.startsWith("/ranchos/r1/animales") && "categoria=cria_lactante" in it && "situacion=activo" in it })
        assertEquals(1, paths.count { it == "/ranchos/r1/parametros" })
        assertTrue(paths.none { it.startsWith("/sync/pull") })
    }

    @Test fun parametersOfAnotherRanchAreRejected() {
        parameters = parameters.replace("\"rancho_id\":\"r1\"", "\"rancho_id\":\"otro\"")
        // No se usan parámetros ajenos ni se guarda nada; la tarea diaria reintenta.
        assertThrows(IllegalStateException::class.java) { runBlocking { source().load() } }
        assertNull(cache.load("user-1", "r1"))
    }

    @Test fun movesEweToBirthPenOn19NovEvenWithoutInternet() = runBlocking {
        // CA-21.3: ventana que inicia el 26 nov → el 19 nov avisa, aunque ese día no haya señal.
        source().load()
        available = false
        val presenter = Presenter()
        val runner = AlertRunner(source(), Shown(), presenter)
        val shown = runner.run(at(19))
        val move = shown.single { it.type == AlertType.MOVE_TO_BIRTH_PEN }
        assertEquals("Mover a corral de parto: folio H-12", move.title)
        assertTrue(presenter.shown.contains(move))
    }

    @Test fun overdueWindowAndConfiguredWeaningDaysProduceAlerts() = runBlocking {
        val runner = AlertRunner(source(), Shown(), Presenter())
        // CA-21.5: la ventana terminó el 30 nov y el parto sigue sin registrarse.
        val overdue = runner.run(at(1, 12)).single { it.type == AlertType.BIRTH_NOT_REGISTERED }
        assertEquals("Parto no registrado: revisar o avisar al veterinario", overdue.title)
        // CA-11.2: el rancho está configurado a 60 días; C-1 nació el 20 sep y cumple 60 el 19 nov.
        val before = AlertRunner(source(), Shown(), Presenter()).run(at(18))
        assertTrue(before.none { it.type == AlertType.WEANING_DUE })
        val weaning = AlertRunner(source(), Shown(), Presenter()).run(at(19)).single { it.type == AlertType.WEANING_DUE }
        assertEquals("Destete pendiente: folio C-1", weaning.title)
    }

    @Test fun noAccessOrNoSessionShowsNothing() = runBlocking {
        source().load()
        forbidden = true
        // Un rancho revocado no conserva avisos, aunque haya datos guardados.
        assertNull(source().load())
        assertNull(source(scope = null).load())
    }

    @Test fun withoutSignalAndWithoutSavedDataTheTaskRetries() {
        available = false
        assertThrows(IOException::class.java) { runBlocking { source().load() } }
        Unit
    }

    @Test fun savedDataIsPerUserAndUnreadableDataIsDiscarded() = runBlocking {
        source().load()
        available = false
        assertNotNull(source().load())
        assertThrows(IOException::class.java) { runBlocking { source(AlertScope("user-2", "r1")).load() } }
        assertNull(AlertInputJson.decode("{no es json"))
        // Un parámetro fuera de rango usa el valor por omisión de la BD.
        val (settings, _) = RemoteAlertDataSource.parse(com.google.gson.JsonParser.parseString(
            """{"rancho_id":"r1","aviso_parto_dias_antes":99,"dias_alerta_destete":45,"zona_horaria":"Zona/Inexistente"}""").asJsonObject)
        assertEquals(AlertSettings(), settings)
    }
}
