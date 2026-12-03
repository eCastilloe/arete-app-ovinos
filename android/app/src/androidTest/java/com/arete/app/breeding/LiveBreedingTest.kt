package com.arete.app.breeding

import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.alerts.*
import com.arete.app.data.model.BirthDateFormat
import com.arete.app.data.model.BreedingForm
import com.arete.app.data.model.BreedingMethod
import com.arete.app.data.model.Diagnosis
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.HttpException
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Opt-in: registra IA y TE, sucesivamente, solo en la hembra QA EB suministrada.
 * Cada evento se cierra como Vacía y EB queda en Mantenimiento. Verifica la API,
 * las notificaciones reales del sistema y la copia local utilizada sin conexión.
 * No modifica otras hembras ni permisos. Credenciales solo en argumentos de ejecución.
 */
class LiveBreedingTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = instrumentation.targetContext
    private val app get() = (context.applicationContext as AreteApplication).container

    @Test fun externalIaAndTePersistAndEmptyCancelsTheirRealNotifications() = runBlocking {
        assumeTrue("Requiere liveBreeding=true", args.getString("liveBreeding") == "true")
        require(args.getString("allowTestWrites") == "true") { "Falta autorización explícita de escritura de prueba" }
        require(BuildConfig.DEBUG && BuildConfig.API_BASE_URL.startsWith("https://") &&
            BuildConfig.API_BASE_URL == required("apiUrl"))
        val ranchId = identifier("ranchId")
        val femaleId = identifier("femaleId")
        val prefix = required("fixturePrefix")
        require(prefix.matches(Regex("QA-JG-[A-Za-z0-9-]{1,20}")))
        val date = LocalDate.parse(required("serviceDate"))
        val zone = ZoneId.of("America/Mexico_City")
        require(LocalDate.now(zone).isAfter(date.plusDays(152))) { "La fecha debe producir un aviso de parto vencido para esta prueba" }
        val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
        require(notifications.areNotificationsEnabled()) { "La prueba necesita los avisos ya habilitados; no cambia permisos" }
        val evidence = File(context.getExternalFilesDir(null), "hu38-live-evidence").apply { mkdirs() }
        val report = File(evidence, "$prefix-results.txt")
        report.appendText("HU-38: IA/TE y avisos reales, fixture $prefix-EB.\n")
        report.appendText("API y notificaciones reales; transporte sin conexión controlado únicamente para comprobar la caché. Sin prueba de RLS entre dos ranchos.\n")

        val publicClient = OkHttpClient.Builder().connectTimeout(90, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS).build()
        fun retrofit(client: OkHttpClient) = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
            .client(client).addConverterFactory(GsonConverterFactory.create()).build()
        val auth = retrofit(publicClient).create(ApiService::class.java)
        val client = publicClient.newBuilder().addInterceptor(AuthInterceptor(app.tokenStorage, auth)).build()
        val api = retrofit(client).create(LiveBreedingVerificationApi::class.java)
        val previous = app.tokenStorage.getSession()
        try {
            // La pantalla de login trabaja sin sesión. Al arrancar el proceso de pruebas,
            // startSync puede renovar la sesión previa mientras login usa compareAndSet.
            // Preparar el mismo estado que la UI evita competir con esa renovación; no
            // se desactiva la guardia de producción ni se reintenta un login fallido.
            app.authRepository.logout()
            withTimeout(5_000) { app.tokenStorage.sessionFlow.first { it == null } }
            val login = app.authRepository.login(required("producerEmail"), required("producerPassword"))
            if (login.isFailure) {
                val error = requireNotNull(login.exceptionOrNull())
                val location = error.stackTrace.firstOrNull { it.className.startsWith("com.arete.app.") }
                    ?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "sin ubicación de app"
                val diagnostic = "${error.javaClass.simpleName}; " +
                    ((error as? HttpException)?.let { "HTTP ${it.code()}; " } ?: "") + location
                // No imprimir message/toString, cuerpos HTTP, parámetros ni tokens.
                report.appendText("FALLO login: $diagnostic. No se crearon empadres.\n")
                fail("El login de prueba falló: $diagnostic")
            }
            val ranch = app.authRepository.getRanches().single { it.ranchId == ranchId }
            require(ranch.name == "Rancho Demo" && ranch.canCapture)
            val session = requireNotNull(app.tokenStorage.getSession())
            val userId = requireNotNull(session.userId)
            val active = withTimeout(5_000) { app.activeRanch.context.filterNotNull().first { it.sessionId == session.sessionId } }
            if (active.ranch.ranchId != ranchId) app.activeRanch.choose(ranchId)
            withTimeout(5_000) { app.activeRanch.context.filterNotNull().first { it.sessionId == session.sessionId && it.ranch.ranchId == ranchId } }
            val cache = PreferencesAlertInputCache(context)
            app.alertPresenter.createChannel()

            listOf(BreedingMethod.INSEMINATION, BreedingMethod.EMBRYO).forEach { method ->
                // La API se consulta de nuevo ANTES de cada creación: jamás se actúa sobre otro animal.
                verifyFemale(api.animal(femaleId), femaleId, ranchId, prefix)
                assertTrue("EB no debe tener un empadre abierto", api.events(ranchId, femaleId).none { it.text("resultado") == "en_curso" })
                val repository = app.breedingRepository
                val scope = repository.load()
                require(scope.ranchId == ranchId && scope.sessionId == session.sessionId)
                require(scope.females.single { it.id == femaleId }.form.folio == "$prefix-EB")
                val external = "QA prueba ${method.code}"
                val event = repository.save(scope, BreedingForm(selected = setOf(femaleId), method = method,
                    externalSire = external, startDate = date.format(BirthDateFormat))).single()
                assertEquals(femaleId, event.femaleId)
                assertEquals(method.code, event.method)
                assertEquals(date.plusDays(148), event.windowStart)
                assertEquals(date.plusDays(152), event.windowEnd)
                report.appendText("Creado ${method.code}: ${event.id}; ventana ${event.windowStart} a ${event.windowEnd}.\n")
                val persisted = api.events(ranchId, femaleId).single { it.text("id") == event.id }
                assertEquals(external, persisted.text("semental_externo"))
                assertNull(persisted.text("semental_id"))
                assertEquals("en_curso", persisted.text("resultado"))
                assertEquals("empadre", api.animal(femaleId).text("estado_reproductivo"))

                app.alertRunner.run()
                val key = "${AlertType.BIRTH_NOT_REGISTERED.name}:${event.id}"
                waitForNotification(notifications, key, present = true)
                val before = requireNotNull(cache.load(userId, ranchId))
                assertTrue(before.births.any { it.eventId == event.id })
                val otherBirths = before.births.filterNot { it.eventId == event.id }
                val otherNotifications = notifications.activeNotifications.mapNotNull { it.tag }.filterNot { it == key }.toSet()

                val closed = repository.diagnose(scope, event.id, Diagnosis.EMPTY)
                assertEquals("vacia", closed.status)
                assertEquals("sin_parto", closed.result)
                waitForNotification(notifications, key, present = false)
                assertTrue("Se conservan los demás avisos", notifications.activeNotifications.mapNotNull { it.tag }.toSet().containsAll(otherNotifications))
                verifyFemale(api.animal(femaleId), femaleId, ranchId, prefix)
                val after = api.events(ranchId, femaleId).single { it.text("id") == event.id }
                assertEquals("vacia", after.text("prenez_estado"))
                assertEquals("sin_parto", after.text("resultado"))
                assertTrue(api.expected(ranchId).none { it.text("evento_id") == event.id })
                val cached = requireNotNull(cache.load(userId, ranchId))
                assertEquals(otherBirths, cached.births)
                assertEquals(before.lambs, cached.lambs)

                // Falla únicamente este transporte de prueba; no se apaga la red del emulador.
                val offline = RemoteAlertDataSource({ AlertScope(userId, ranchId) }, UnavailableAlertApi(), cache)
                val shown = mutableListOf<Alert>()
                val runner = AlertRunner(offline, MemoryShownStore(), object : AlertPresenter {
                    override fun show(alert: Alert): Boolean { shown += alert; return true }
                    override fun cancel(key: String) = Unit
                })
                runner.run(Instant.now())
                assertTrue("El recorrido con la copia sin conexión no recupera el aviso cerrado", shown.none { it.sourceId == event.id })
                assertTrue(notifications.activeNotifications.none { it.tag == key })
                report.appendText("PASS ${method.code}: persistencia externa y ventana; aviso real presente antes y ausente después de Vacía; ficha Mantenimiento; evento fuera de partos esperados; caché y recorrido sin conexión no lo regeneran; otros avisos conservados.\n")
            }
            report.appendText("COMPLETO: dos eventos QA cerrados; EB queda vacía/Mantenimiento. No se modificaron otras hembras.\n")
        } finally {
            app.tokenStorage.saveSession(previous)
            client.connectionPool.evictAll()
            publicClient.connectionPool.evictAll()
        }
    }

    private fun verifyFemale(row: JsonObject, femaleId: String, ranchId: String, prefix: String) {
        assertEquals(femaleId, row.text("id"))
        assertEquals(ranchId, row.text("rancho_id"))
        assertEquals("$prefix-EB", row.text("folio"))
        assertEquals("Prueba controlada HU-35/HU-38; lote $prefix. Datos ficticios; no usar para indicadores reales.", row.text("observaciones"))
        assertEquals("H", row.text("sexo"))
        assertEquals("vientre", row.text("categoria"))
        assertEquals("activo", row.text("situacion"))
        assertEquals("vacia", row.text("estado_reproductivo"))
        assertFalse(row.get("es_externo").asBoolean)
        assertFalse(row.get("nacimiento_bloqueado").asBoolean)
    }

    private fun waitForNotification(manager: NotificationManager, key: String, present: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (manager.activeNotifications.any { it.tag == key } != present && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
        }
        assertEquals("Estado del aviso de este evento", present, manager.activeNotifications.any { it.tag == key })
    }
    private fun required(name: String) = requireNotNull(args.getString(name)?.takeIf { it.isNotBlank() }) { "Falta argumento $name" }
    private fun identifier(name: String) = UUID.fromString(required(name)).toString()
    private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString
}

private interface LiveBreedingVerificationApi {
    @GET("animales/{id}") suspend fun animal(@Path("id") id: String): JsonObject
    @GET("ranchos/{ranchId}/empadres") suspend fun events(@Path("ranchId") ranchId: String,
        @Query("hembra_id") femaleId: String, @Query("tamano") pageSize: Int = 500): List<JsonObject>
    @GET("ranchos/{ranchId}/partos-esperados") suspend fun expected(@Path("ranchId") ranchId: String): List<JsonObject>
}

private class UnavailableAlertApi : AlertApiService {
    override suspend fun expectedBirths(ranchId: String): List<ExpectedBirthDto> = throw IOException("Sin conexión de prueba")
    override suspend fun animals(ranchId: String, page: Int, pageSize: Int, situation: String, category: String): AlertAnimalPageDto =
        throw IOException("Sin conexión de prueba")
    override suspend fun parameters(ranchId: String): JsonObject = throw IOException("Sin conexión de prueba")
}

private class MemoryShownStore : ShownAlertStore {
    private var values = emptyMap<String, LocalDate>()
    override fun shown() = values
    override fun replace(shown: Map<String, LocalDate>) { values = shown }
}
