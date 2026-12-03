package com.arete.app.animal

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.data.model.AnimalCategory
import com.arete.app.data.model.BirthDateFormat
import com.arete.app.data.model.WeaningDestination
import com.arete.app.data.model.WeaningForm
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import com.arete.app.data.repository.WeaningException
import com.arete.app.data.repository.WeaningResult
import com.arete.app.data.repository.weaningBody
import com.arete.app.data.sync.SyncScheduler
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * HU-35: recorrido real en tres ejecuciones: prepare (con red), capture (sin red), verify (con red).
 * La red se cambia desde la UI del emulador entre fases. Este test no cambia ajustes ni sesión,
 * no crea animales y no envía /destetes ni /sync/push directamente: usa los componentes de la app.
 * Solo consume una cría QA preexistente. El manifiesto entre procesos contiene IDs y datos de prueba,
 * nunca tokens o contraseñas. Una preparación no puede sobrescribir una prueba ya capturada.
 */
class LiveWeaningOfflineTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val app get() = (context.applicationContext as AreteApplication).container
    private val preferences get() = context.getSharedPreferences("hu35_offline_validation", Context.MODE_PRIVATE)

    @Test fun fixtureTraversesRealOfflineQueueAndWorkManager() = runBlocking {
        assumeTrue("Requiere liveWeaningOffline=true", args.getString("liveWeaningOffline") == "true")
        require(args.getString("allowTestWrites") == "true")
        require(BuildConfig.DEBUG && BuildConfig.API_BASE_URL == required("apiUrl") &&
            BuildConfig.API_BASE_URL.startsWith("https://"))
        val prefix = required("fixturePrefix")
        require(prefix.matches(Regex("QA-HU35-[A-Za-z0-9-]{1,16}")))
        val key = "$prefix:${identifier("animalId")}"
        when (required("phase")) {
            "prepare" -> prepare(prefix, key)
            "capture" -> capture(readManifest(key), key)
            "verify" -> verify(readManifest(key), key)
            else -> error("phase debe ser prepare, capture o verify")
        }
    }

    private suspend fun prepare(prefix: String, key: String) {
        requireOnline()
        check(preferences.getString(key, null) == null) { "Este lote ya tiene un manifiesto; no se sobrescribe ni se repite su preparación." }
        app.authRepository.validateSession().getOrThrow()
        val session = requireNotNull(app.tokenStorage.getSession()).also { check(!it.isDemo && it.userId != null) }
        val ranch = app.activeRanch.requireCurrent()
        check(ranch.ranch.ranchId == identifier("ranchId") && ranch.ranch.name == "Rancho Demo" && ranch.ranch.canCapture)
        // La reconexión puede activar toda la cola de este usuario. No se inicia esta prueba si
        // ya hay trabajo ajeno pendiente: así el único envío esperado es el fixture autorizado.
        assertTrue("La cola del usuario debe estar vacía antes de comenzar", app.database.pendingOperationDao()
            .nextBatch(requireNotNull(session.userId), 1).isEmpty())
        val manifest = Manifest(prefix, identifier("animalId"), required("animalFolio"),
            identifier("ranchId"), requireNotNull(session.userId), required("fixtureMarker"),
            LocalDate.parse(required("testDate")).toString(), required("weightKg"),
            required("destination"), UUID.randomUUID().toString())
        require(manifest.folio.startsWith("$prefix-"))
        require(manifest.marker == "Prueba controlada HU-35; lote $prefix. Datos ficticios; no usar para indicadores reales.")
        require(LocalDate.parse(manifest.date) == LocalDate.now(ZoneId.of("America/Mexico_City")))
        require(manifest.destination == WeaningDestination.FATTENING.code)
        require(manifest.weight == "19.50")
        client().use { service ->
            verifyFixture(service.api.animal(manifest.animalId), manifest, expectSuckling = true)
            assertTrue("El fixture debe estar sin pesajes previos", service.api.weights(manifest.ranchId, manifest.animalId).isEmpty())
        }
        app.ranchSnapshots.download(manifest.userId, ranch.ranch)
        val snapshot = requireNotNull(app.ranchSnapshots.load(manifest.userId, manifest.ranchId))
        val cached = requireNotNull(snapshot.animals.singleOrNull { it.text("id") == manifest.animalId })
        verifyFixture(cached, manifest, expectSuckling = true)
        checkCurrent(manifest)
        val loaded = app.weaningRepository.load(manifest.animalId)
        assertEquals(manifest.folio, loaded.animal.form.folio)
        persist(key, manifest)
        report(manifest, "PREPARED: fixture, sesión/rancho, cola vacía y snapshot real verificados. UUID ${manifest.weaningId}. Cortar red desde la UI antes de capture.")
    }

    private suspend fun capture(manifest: Manifest, key: String) {
        requireOffline()
        checkCurrent(manifest)
        check(manifest.phase != "verified") { "La prueba ya terminó; no se vuelve a capturar." }
        val existing = operation(manifest.weaningId)
        val pending = app.database.pendingOperationDao().nextBatch(manifest.userId, 100)
        check(pending.all { it.entityId == manifest.weaningId && it.entityName == "destete" }) {
            "Aparecieron operaciones ajenas; detener la prueba y revisar la cola antes de reconectar."
        }
        val form = manifest.form()
        if (existing == null) {
            check(manifest.phase == "prepared")
            val repository = app.weaningRepository
            val loaded = repository.load(manifest.animalId)
            assertEquals(manifest.folio, loaded.animal.form.folio)
            assertEquals(manifest.ranchId, loaded.animal.ranchId)
            assertEquals(AnimalCategory.SUCKLING, loaded.animal.form.category)
            requireOffline()
            assertEquals(WeaningResult.SAVED_OFFLINE, repository.save(loaded, manifest.weaningId, form))
        }
        val queued = requireNotNull(operation(manifest.weaningId))
        verifyOperation(queued, manifest)
        assertEquals("pending", queued.status)
        assertEquals(weaningBody(manifest.weaningId, manifest.animalId, form), JsonParser.parseString(queued.payload))
        // La misma cría no se puede volver a capturar desde una pantalla nueva.
        val reopening = runCatching { app.weaningRepository.load(manifest.animalId) }.exceptionOrNull()
        assertTrue("Reabrir debe informar el destete pendiente", reopening is WeaningException && reopening.reloadRequired &&
            reopening.explanation.contains("pendiente de enviarse"))
        assertEquals(queued.opId, requireNotNull(operation(manifest.weaningId)).opId)
        requireOffline()
        persist(key, manifest.copy(phase = "captured", operationId = queued.opId))
        report(manifest, "CAPTURED: sin red real, SAVED_OFFLINE; una operación Room ${queued.opId}, UUID/cuerpo intactos y reapertura bloqueada. Recuperar red desde la UI antes de verify.")
    }

    private suspend fun verify(manifest: Manifest, key: String) {
        requireOnline()
        check(manifest.phase == "captured" || manifest.phase == "verified") { "Primero debe terminar capture sin red." }
        checkCurrent(manifest)
        val pending = app.database.pendingOperationDao().nextBatch(manifest.userId, 100)
        check(pending.all { it.entityId == manifest.weaningId && it.entityName == "destete" }) {
            "Hay operaciones ajenas pendientes; esta prueba no solicita enviarlas."
        }
        val initial = requireNotNull(operation(manifest.weaningId))
        verifyOperation(initial, manifest)
        if (initial.status == "pending") SyncScheduler.request(context)
        // Se espera al SyncWorker real. No se llama a SyncProcessor ni a /sync/push desde el test.
        val synced = withTimeout(120_000) {
            var row = requireNotNull(operation(manifest.weaningId))
            while (row.status == "pending") {
                delay(500)
                checkCurrent(manifest)
                row = requireNotNull(operation(manifest.weaningId))
            }
            row
        }
        verifyOperation(synced, manifest)
        assertEquals("El worker debe aplicar el destete, no rechazarlo: ${synced.resultDetail}", "synced", synced.status)
        assertEquals(manifest.operationId, synced.opId)
        assertEquals(weaningBody(manifest.weaningId, manifest.animalId, manifest.form()), JsonParser.parseString(synced.payload))
        client().use { service ->
            val animal = service.api.animal(manifest.animalId)
            verifyFixture(animal, manifest, expectSuckling = false)
            assertEquals("cordero_engorda", animal.text("categoria"))
            assertEquals("engorda", animal.text("destino"))
            val weights = service.api.weights(manifest.ranchId, manifest.animalId)
            assertEquals("La sincronización no debe duplicar el pesaje", 1, weights.size)
            assertEquals("destete", weights.single().text("tipo"))
            assertEquals(manifest.date, weights.single().text("fecha"))
            assertEquals(manifest.weight.toDouble(), weights.single().get("peso_kg").asDouble, 0.0001)
        }
        checkCurrent(manifest)
        persist(key, manifest.copy(phase = "verified"))
        report(manifest, "VERIFIED: SyncWorker real → Room synced, mismo op_id/UUID/cuerpo; GET real engorda, ${manifest.weight} kg, ${manifest.date} y exactamente un pesaje de destete. Sin escrituras directas del test a la API.")
    }

    private suspend fun checkCurrent(manifest: Manifest) {
        val session = requireNotNull(app.tokenStorage.getSession())
        check(!session.isDemo && session.userId == manifest.userId)
        val ranch = app.activeRanch.requireCurrent()
        check(ranch.ranch.ranchId == manifest.ranchId && ranch.ranch.name == "Rancho Demo" && ranch.ranch.canCapture)
    }

    private fun verifyFixture(row: JsonObject, manifest: Manifest, expectSuckling: Boolean) {
        assertEquals(manifest.animalId, row.text("id"))
        assertEquals(manifest.folio, row.text("folio"))
        assertEquals(manifest.ranchId, row.text("rancho_id"))
        assertEquals(manifest.marker, row.text("observaciones"))
        assertEquals("H", row.text("sexo"))
        assertEquals("activo", row.text("situacion"))
        assertFalse(row.get("es_externo").asBoolean)
        assertNull("Fixture independiente, sin modificar el estado de ninguna madre", row.text("madre_id"))
        if (expectSuckling) assertEquals("cria_lactante", row.text("categoria"))
    }

    private data class Manifest(val prefix: String, val animalId: String, val folio: String, val ranchId: String,
        val userId: String, val marker: String, val date: String, val weight: String, val destination: String,
        val weaningId: String, val phase: String = "prepared", val operationId: String? = null) {
        fun form() = WeaningForm(WeaningDestination.entries.single { it.code == destination }, weight,
            LocalDate.parse(date).format(BirthDateFormat))
    }
    private data class Operation(val opId: String, val entityId: String, val userId: String, val ranchId: String,
        val payload: String, val status: String, val resultDetail: String?)

    /** Solo lectura para comprobar el estado final: pendingFor deja de devolver filas sincronizadas. */
    private fun operation(weaningId: String): Operation? = app.database.openHelper.readableDatabase.query(
        SimpleSQLiteQuery("SELECT opId, entityId, userId, ranchId, payload, status, resultDetail FROM pending_operations WHERE entityName = 'destete' AND entityId = ?", arrayOf(weaningId))
    ).use { cursor ->
        check(cursor.count <= 1) { "Se generó más de una operación para el mismo destete." }
        if (!cursor.moveToFirst()) null else Operation(cursor.getString(0), cursor.getString(1), cursor.getString(2),
            cursor.getString(3), cursor.getString(4), cursor.getString(5), if (cursor.isNull(6)) null else cursor.getString(6))
    }
    private fun verifyOperation(row: Operation, manifest: Manifest) {
        assertEquals(manifest.weaningId, row.entityId)
        assertEquals(manifest.userId, row.userId)
        assertEquals(manifest.ranchId, row.ranchId)
    }
    private fun persist(key: String, manifest: Manifest) {
        check(preferences.edit().putString(key, Gson().toJson(manifest)).commit())
    }
    private fun readManifest(key: String): Manifest {
        val stored = requireNotNull(preferences.getString(key, null)) { "Ejecuta prepare primero." }
        return Gson().fromJson(stored, Manifest::class.java).also {
            check(it.animalId == identifier("animalId") && it.prefix == required("fixturePrefix") && it.ranchId == identifier("ranchId"))
        }
    }
    private fun report(manifest: Manifest, message: String) {
        val directory = File(context.getExternalFilesDir(null), "hu35-live-evidence").apply { mkdirs() }
        File(directory, "${manifest.prefix}-offline.txt").appendText("$message\n")
    }
    private fun requireOnline() = check(hasNetwork()) { "Esta fase requiere red; recuperarla desde la UI del emulador." }
    private fun requireOffline() = check(!hasNetwork()) { "Esta fase exige red desconectada de verdad; cortarla desde la UI del emulador." }
    private fun hasNetwork(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
    private fun client(): ReadClient {
        val base = OkHttpClient.Builder().connectTimeout(90, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
        fun retrofit(client: OkHttpClient) = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
            .client(client).addConverterFactory(GsonConverterFactory.create()).build()
        val auth = retrofit(base).create(ApiService::class.java)
        val authenticated = base.newBuilder().addInterceptor(AuthInterceptor(app.tokenStorage, auth)).build()
        return ReadClient(retrofit(authenticated).create(OfflineWeaningReadApi::class.java), base, authenticated)
    }
    private class ReadClient(val api: OfflineWeaningReadApi, private val base: OkHttpClient,
        private val authenticated: OkHttpClient) : java.io.Closeable {
        override fun close() { base.connectionPool.evictAll(); authenticated.connectionPool.evictAll() }
    }
    private fun required(name: String) = requireNotNull(args.getString(name)?.takeIf { it.isNotBlank() }) { "Falta argumento $name" }
    private fun identifier(name: String) = UUID.fromString(required(name)).toString()
    private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString
}

private interface OfflineWeaningReadApi {
    @GET("animales/{id}") suspend fun animal(@Path("id") id: String): JsonObject
    @GET("ranchos/{ranchId}/pesajes") suspend fun weights(@Path("ranchId") ranchId: String,
        @Query("animal_id") animalId: String): List<JsonObject>
}
