package com.arete.app.alerts

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.MainActivity
import com.arete.app.data.remote.ApiService
import com.arete.app.data.remote.AuthInterceptor
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Opt-in HU-35: entrega tardía del PendingIntent de una notificación REAL anterior al logout.
 * Logout sí cancela el aviso; NO se afirma que siga visible después ni que haya vencido un JWT.
 * Login/logout y navegación usan la UI real, y el formulario consulta la API configurada.
 * No confirma un destete, no crea fixtures, no cambia permisos ni modifica tokens del servidor.
 *
 * Argumentos: liveNotificationSession=true, apiUrl, ranchId, animalId, animalFolio,
 * fixturePrefix (QA-HU35-...), fixtureMarker (observaciones completas), producerEmail y
 * producerPassword. Comparte esos argumentos de fixture con LiveWeaningOfflineTest.
 * La cría preexistente debe seguir
 * activa/lactante, superar la edad de aviso y pertenecer a Rancho Demo. Cola local vacía.
 * Por defecto termina sin sesión; keepSession=true conserva el login únicamente si aprueba.
 * La apertura manual con app cerrada se acredita aparte; este test no mata el proceso.
 */
class NotificationSessionNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val container get() = (instrumentation.targetContext.applicationContext as AreteApplication).container

    @Test fun savedRealNotificationRequiresLoginThenOpensItsLambAndBackStack() {
        assumeTrue("Requiere liveNotificationSession=true", args.getString("liveNotificationSession") == "true")
        require(BuildConfig.DEBUG && BuildConfig.API_BASE_URL.startsWith("https://") &&
            BuildConfig.API_BASE_URL == required("apiUrl"))
        val ranchId = identifier("ranchId")
        val animalId = identifier("animalId")
        val folio = required("animalFolio")
        val prefix = required("fixturePrefix")
        val marker = required("fixtureMarker")
        require(prefix.matches(Regex("QA-HU35-[A-Za-z0-9-]{1,16}")))
        require(folio.startsWith("$prefix-"))
        require(marker == "Prueba controlada HU-35; lote $prefix. Datos ficticios; no usar para indicadores reales.")
        val manager = instrumentation.targetContext.getSystemService(NotificationManager::class.java)
        assertTrue("Habilitar notificaciones antes de esta prueba", manager.areNotificationsEnabled())
        assertQueueEmpty()

        val publicClient = OkHttpClient.Builder().connectTimeout(90, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS).build()
        fun retrofit(client: OkHttpClient) = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL)
            .client(client).addConverterFactory(GsonConverterFactory.create()).build()
        val auth = retrofit(publicClient).create(ApiService::class.java)
        val client = publicClient.newBuilder().addInterceptor(AuthInterceptor(container.tokenStorage, auth)).build()
        val api = retrofit(client).create(NotificationFixtureReadApi::class.java)
        var completed = false
        try {
            runBlocking { container.authRepository.logout(); container.alertRunner.clear() }
            withMainActivity {
                loginThroughUi()
                val ranch = runBlocking { requireNotNull(container.activeRanch.current()) }
                // El login debe abrir directamente el rancho de prueba; no cambiamos el contexto a escondidas.
                assertEquals(ranchId, ranch.ranch.ranchId)
                assertEquals("Rancho Demo", ranch.ranch.name)
                assertTrue(ranch.ranch.canCapture)
                val initial = runBlocking { api.animal(animalId) }
                assertEquals(animalId, initial.text("id"))
                assertEquals(ranchId, initial.text("rancho_id"))
                assertEquals(folio, initial.text("folio"))
                assertEquals("El marcador QA debe coincidir completo", marker, initial.text("observaciones"))
                assertEquals("activo", initial.text("situacion"))
                assertEquals("cria_lactante", initial.text("categoria"))

                // Generación de producción, con datos del rancho; no construimos un Alert ni un Intent ficticio.
                runBlocking { container.alertRunner.run() }
                val key = "${AlertType.WEANING_DUE.name}:$animalId"
                compose.waitUntil(15_000) { manager.activeNotifications.any { it.tag == key } }
                val notification = manager.activeNotifications.single { it.tag == key }.notification
                assertEquals(NotificationAlertPresenter.CHANNEL_ID, notification.channelId)
                assertEquals("Destete pendiente: folio $folio",
                    notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
                val savedPendingIntent = requireNotNull(notification.contentIntent)
                assertEquals(instrumentation.targetContext.packageName, savedPendingIntent.creatorPackage)

                compose.onNodeWithText("Inicio").performClick()
                waitForText("Cerrar sesión")
                compose.onNodeWithText("Cerrar sesión").performScrollTo().performClick()
                waitForText("Entrar a tu rancho")
                assertNull(runBlocking { container.tokenStorage.getSession() })
                compose.waitUntil(10_000) { manager.activeNotifications.none { it.tag == key } }
                compose.onNodeWithTag("weaning-form").assertDoesNotExist()

                // Reproduce una entrega tardía del PendingIntent real que el sistema emitió antes del logout.
                savedPendingIntent.send()
                instrumentation.waitForIdleSync()
                waitForText("Entrar a tu rancho")
                compose.onNodeWithTag("weaning-form").assertDoesNotExist()
                compose.onNodeWithTag("inventory-list").assertDoesNotExist()
                assertNull(runBlocking { container.tokenStorage.getSession() })

                loginThroughUi(waitForInventory = false)
                compose.waitUntil(130_000) {
                    compose.onAllNodesWithTag("weaning-kg").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("weaning-form").assertIsDisplayed()
                compose.onNodeWithText("Arete $folio").assertIsDisplayed()
                assertEquals(ranchId, runBlocking { container.activeRanch.current()?.ranch?.ranchId })
                compose.onNodeWithText("Entrar a tu rancho").assertDoesNotExist()

                // No guardar: comprobamos la ruta de regreso que construye la notificación.
                compose.onNodeWithTag("weaning-back").performScrollTo().performClick()
                waitForText("Ficha del animal")
                compose.onNodeWithTag("detail-back").assertIsDisplayed().performClick()
                waitForTag("inventory-list")
                assertEquals("El recorrido no cambia la cría", initial, runBlocking { api.animal(animalId) })
                assertQueueEmpty()
            }
            // El recorrido solo cuenta como completo después de destruir sus Activities.
            completed = true
        } finally {
            if (!completed || args.getString("keepSession") != "true") {
                runBlocking { container.authRepository.logout(); container.alertRunner.clear() }
            }
            client.connectionPool.evictAll()
            publicClient.connectionPool.evictAll()
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "\nHU35 PASS: notificación real capturada; logout UI canceló aviso y sesión; " +
                "PendingIntent anterior exigió login UI; abrió la cría QA correcta y volvió ficha→inventario. " +
                "Activities cerradas y limpieza terminada. Sin confirmar destete. Entrega tardía controlada, " +
                "no expiración JWT ni toque manual tras logout.\n")
        })
    }

    /**
     * Un PendingIntent de producción puede abrir/reutilizar otra Activity/tarea. ActivityScenario
     * sigue una sola instancia y su Intent inicial; aquí se cierra el conjunto realmente observado.
     * Closeable.use conserva la excepción original y adjunta un posible fallo de cierre, sin ocultarlo.
     */
    private fun withMainActivity(block: () -> Unit) {
        finishMainActivities()
        Closeable { finishMainActivities() }.use {
            instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            block()
        }
    }

    private fun finishMainActivities() {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        var remaining = 0
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            instrumentation.runOnMainSync {
                val activities = Stage.values().filter { it != Stage.DESTROYED }
                    .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
                activities.filterNot { it.isFinishing || it.isDestroyed }.forEach { it.finish() }
                remaining = activities.count { !it.isDestroyed }
            }
            instrumentation.waitForIdleSync()
            if (remaining > 0) SystemClock.sleep(50)
        } while (remaining > 0 && SystemClock.elapsedRealtime() < deadline)
        assertEquals("Todas las MainActivity de la prueba deben terminar en DESTROYED", 0, remaining)
    }

    private fun loginThroughUi(waitForInventory: Boolean = true) {
        waitForText("Entrar a tu rancho")
        compose.onNodeWithText("Usuario (correo)").performScrollTo().performTextReplacement(required("producerEmail"))
        compose.onNodeWithText("Contraseña", substring = false).performScrollTo().performTextReplacement(required("producerPassword"))
        compose.onNodeWithText("Entrar", substring = false).performScrollTo().performClick()
        if (waitForInventory) waitForTag("inventory-list")
    }

    private fun assertQueueEmpty() {
        container.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM pending_operations WHERE status = 'pending'").use {
            check(it.moveToFirst())
            assertEquals("Sin operaciones pendientes antes de probar solo navegación", 0, it.getInt(0))
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(130_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun waitForTag(tag: String) {
        compose.waitUntil(130_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun required(name: String) = requireNotNull(args.getString(name)?.takeIf { it.isNotBlank() }) { "Falta argumento $name" }
    private fun identifier(name: String) = UUID.fromString(required(name)).toString()
    private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString
}

private interface NotificationFixtureReadApi {
    @GET("animales/{id}") suspend fun animal(@Path("id") id: String): JsonObject
}
