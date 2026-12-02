package com.arete.app.birth

import com.arete.app.birth.BirthFixtures.context
import com.arete.app.birth.BirthFixtures.today
import com.arete.app.birth.BirthFixtures.validForm
import com.arete.app.data.local.PhotoCompression
import com.arete.app.data.model.*
import com.arete.app.data.remote.BirthApiService
import com.arete.app.data.remote.BirthDto
import com.arete.app.data.repository.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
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
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** HU-26: el parto se guarda en la API, sus rechazos van junto al campo y la foto se sube con URL firmada. */
class RemoteBirthRepositoryTest {
    private val photoBytes = "foto-de-las-crias".toByteArray()
    private val photo = BirthPhoto("/fotos/parto.jpg", photoBytes.size, PhotoCompression.sha256(photoBytes), id = "foto-1")
    private val form = validForm().copy(photo = photo)

    /** Respuestas por "MÉTODO /ruta"; las que no estén dan 500. */
    private val routes = mutableMapOf<String, () -> Pair<Int, String>>()
    private val requests = mutableListOf<String>()
    private val bodies = mutableMapOf<String, String>()
    private val puts = mutableListOf<String>()
    private var putCode = 200
    private val queued = mutableListOf<Pair<String, JsonObject>>()
    private val saved = mutableListOf<BirthDto>()
    private var retries = 0
    private val store = object : PendingBirthPhotoStore {
        val photos = linkedMapOf<String, PendingBirthPhoto>()
        override fun all() = photos.values.toList()
        override fun add(photo: PendingBirthPhoto) { photos[photo.photoId] = photo }
        override fun remove(photoId: String) { photos.remove(photoId) }
    }
    private var files = mapOf(photo.path to photoBytes)
    private var beforeWrite: suspend () -> Unit = {}

    private val api: BirthApiService by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val key = "${request.method} ${request.url.encodedPath}"
            requests += key
            request.body?.let { body -> bodies[key] = Buffer().also(body::writeTo).readUtf8() }
            val (code, body) = routes[key]?.invoke() ?: (500 to "{}")
            okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("prueba")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        Retrofit.Builder().baseUrl("https://api.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(BirthApiService::class.java)
    }
    private val uploader by lazy {
        BirthPhotoUploader(api, store, { url, _, bytes -> puts += url; assertArrayEquals(photoBytes, bytes); putCode }, { files[it] })
    }
    private val repository by lazy {
        RemoteBirthRepository({ error("no se usa") }, api, { ranchId, id, body -> queued += "$ranchId/$id" to body }, uploader,
            { "usuario-1" }, { saved += it }, { retries++ }, { today },
            { OffsetDateTime.of(2026, 11, 20, 9, 30, 0, 0, ZoneOffset.ofHours(-6)) }, { beforeWrite() })
    }

    private fun birthJson(id: String = "parto-1", photoState: String = "pendiente") = """
        {"id":"$id","rancho_id":"rancho-1","madre_id":"m-101","madre_folio":"101","fecha_parto":"2026-11-18",
         "tipo_parto":"gemelar","crias_nacidas":2,"crias_vivas":2,"estado":"activo","alta_extemporanea":false,
         "evento_reproductivo_id":"empadre-9","bloqueado":true,"resumen":"2 crías vivas — elegibles para arete SINIIGA",
         "crias":[{"orden":2,"sexo":"M","nacio_vivo":true,"peso_nacimiento_kg":3.5,"cria_id":"c2","folio":"101-261118-2"},
                  {"orden":1,"sexo":"H","nacio_vivo":true,"peso_nacimiento_kg":3.2,"cria_id":"c1","folio":"101-261118-1"}],
         "fotos":[{"id":"foto-1","ruta":"rancho/x/partos/parto-1/foto-1.jpg","mime":"image/jpeg","estado_subida":"$photoState"}]}
    """.trimIndent()

    private fun photoRoutesOk() {
        routes["POST /fotos/firma"] = { 200 to """{"foto_id":"foto-1","url_subida":"https://bucket.invalid/subir","metodo":"PUT",
            "encabezados":{"content-type":"image/jpeg"},"vence_en":"2026-11-20T17:30:00Z"}""" }
        routes["POST /fotos/foto-1/confirmar"] = { 200 to """{"foto_id":"foto-1","estado_subida":"subida","subida_en":"2026-11-20T15:31:00Z"}""" }
    }

    private fun save() = runBlocking { repository.save(context(), "parto-1", form) }
    private fun rejected(): BirthException = assertThrows(BirthException::class.java) { save() }

    // CA de HU-26: parto válido → se crea en la API con la foto subida por URL firmada.
    @Test fun validBirthIsCreatedThenItsPhotoIsUploadedAndConfirmed() {
        routes["POST /ranchos/rancho-1/partos"] = { 201 to birthJson() }
        photoRoutesOk()
        val receipt = save()

        assertEquals(listOf("POST /ranchos/rancho-1/partos", "POST /fotos/firma", "POST /fotos/foto-1/confirmar"), requests)
        val body = JsonParser.parseString(bodies.getValue("POST /ranchos/rancho-1/partos")).asJsonObject
        assertEquals("parto-1", body["id"].asString)
        assertEquals("m-101", body["madre_id"].asString)
        assertEquals("2026-11-18", body["fecha_parto"].asString)
        assertEquals("m-287", body["semental_id"].asString)
        assertEquals("IA", body["metodo_concepcion"].asString)
        assertEquals("2026-11-20T09:30:00-06:00", body["capturado_en"].asString)
        val lambs = body.getAsJsonArray("crias").map { it.asJsonObject }
        assertEquals(listOf("H", "M"), lambs.map { it["sexo"].asString })
        assertEquals(listOf(3.2, 3.5), lambs.map { it["peso_nacimiento_kg"].asDouble })   // "3,5" → 3.5
        assertEquals("Blanco", lambs[0]["color"].asString)
        val sentPhoto = body.getAsJsonArray("fotos").single().asJsonObject
        assertEquals("foto-1", sentPhoto["id"].asString)
        assertEquals(photo.sha256, sentPhoto["sha256"].asString)
        assertEquals("image/jpeg", sentPhoto["mime"].asString)
        assertEquals(photoBytes.size, sentPhoto["tamano_bytes"].asInt)
        val sign = JsonParser.parseString(bodies.getValue("POST /fotos/firma")).asJsonObject
        assertEquals("parto", sign["entidad"].asString)
        assertEquals("parto-1", sign["entidad_id"].asString)
        assertEquals(listOf("https://bucket.invalid/subir"), puts)

        assertFalse(receipt.queued)
        assertFalse(receipt.photoPending)
        assertEquals("Gemelar", receipt.birthType)
        assertEquals(listOf("101-261118-1", "101-261118-2"), receipt.lambFolios)
        assertTrue(store.photos.isEmpty())
        // CA-21.4: se avisa para quitar los avisos de parto de ese empadre.
        assertEquals("empadre-9", saved.single().breedingEventId)
    }

    // CA de HU-26: OV002 → "Cómo pedir el alta a la Asociación" en la fecha.
    @Test fun outsideWindowGoesToTheDate() {
        routes["POST /ranchos/rancho-1/partos"] = { 409 to """{"codigo":"OV002","detalle":"Fuera de la ventana de registro: solicita el alta a la Asociación"}""" }
        val error = rejected()
        assertEquals(BirthField.DATE, error.field)
        assertEquals(RemoteBirthRepository.OUTSIDE_WINDOW, error.explanation)
        assertFalse(error.reloadRequired)
        assertTrue(queued.isEmpty())
    }

    // CA de HU-26: OV003–OV006 con mensaje claro junto al campo correspondiente.
    @Test fun businessRuleRejectionsGoNextToTheirField() {
        mapOf("OV003" to BirthField.LAMBS, "OV004" to BirthField.PHOTO, "OV005" to BirthField.LAMBS, "OV006" to BirthField.MOTHER)
            .forEach { (code, field) ->
                routes["POST /ranchos/rancho-1/partos"] = { 422 to """{"codigo":"$code","detalle":"genérico"}""" }
                val error = rejected()
                assertEquals(code, field, error.field)
                assertNotEquals(code, "genérico", error.explanation)
            }
    }

    @Test fun validationMessagesOfTheApiAlsoGoToTheirField() {
        routes["POST /ranchos/rancho-1/partos"] = { 422 to """{"detail":"La madre está dada de baja; no se le pueden registrar partos"}""" }
        assertEquals(BirthField.MOTHER, rejected().field)
        routes["POST /ranchos/rancho-1/partos"] = { 422 to """{"detail":"El semental debe ser un macho del rancho"}""" }
        assertEquals("El semental debe ser un macho del rancho.", rejected().explanation)
        routes["POST /ranchos/rancho-1/partos"] = { 422 to """{"detail":[{"type":"fecha_futura","loc":["body","fecha_parto"],
            "msg":"La fecha del parto no puede ser futura","input":"2026-11-21"}]}""" }
        with(rejected()) { assertEquals(BirthField.DATE, field); assertEquals("La fecha del parto no puede ser futura.", explanation) }
    }

    @Test fun sessionPermissionAndRanchErrorsRequireReopening() {
        listOf(401, 403, 404).forEach { code ->
            routes["POST /ranchos/rancho-1/partos"] = { code to "{}" }
            assertTrue("$code", rejected().reloadRequired)
        }
    }

    // CU-05 7a: sin señal, el parto queda en la cola con el mismo cuerpo y la foto pendiente.
    @Test fun withoutSignalTheBirthIsQueuedWithTheSameBody() {
        routes["POST /ranchos/rancho-1/partos"] = { throw UnknownHostException("sin señal") }
        val receipt = save()
        assertTrue(receipt.queued)
        assertTrue(receipt.photoPending)
        assertEquals("rancho-1/parto-1", queued.single().first)
        // Mismo cuerpo que el POST (HU-41); la cola conserva los null explícitos, que la API trata igual que ausentes.
        assertEquals(JsonParser.parseString(bodies.getValue("POST /ranchos/rancho-1/partos")),
            JsonParser.parseString(com.google.gson.Gson().toJson(queued.single().second)))
        assertEquals(listOf("foto-1"), store.photos.keys.toList())
        assertEquals(listOf("POST /ranchos/rancho-1/partos"), requests)
    }

    @Test fun sleepingServerAlsoQueues() {
        routes["POST /ranchos/rancho-1/partos"] = { 503 to "{}" }
        assertTrue(save().queued)
    }

    // Si un intento anterior sí llegó, el mismo id da DUPLICADO: se confirma leyendo el parto.
    @Test fun duplicateOfTheSameIdIsTheEarlierAttempt() {
        routes["POST /ranchos/rancho-1/partos"] = { 409 to """{"codigo":"DUPLICADO","campo":null,"detalle":"El registro ya existe"}""" }
        routes["GET /partos/parto-1"] = { 200 to birthJson(photoState = "subida") }
        val receipt = save()
        assertFalse(receipt.photoPending)
        assertEquals(listOf("POST /ranchos/rancho-1/partos", "GET /partos/parto-1"), requests)
    }

    @Test fun answerForAnotherBirthIsNotTrusted() {
        routes["POST /ranchos/rancho-1/partos"] = { 201 to birthJson(id = "otro") }
        assertTrue(rejected().reloadRequired)
        assertTrue(saved.isEmpty())
    }

    @Test fun changedActiveRanchStopsBeforeSending() {
        beforeWrite = { throw IllegalStateException("otro rancho") }
        assertTrue(rejected().reloadRequired)
        assertTrue(requests.isEmpty())
    }

    // Plan B de la demo: si Supabase falla, el parto queda guardado y la foto se reintenta sola.
    @Test fun failedPhotoUploadKeepsTheBirthAndRetriesLater() {
        routes["POST /ranchos/rancho-1/partos"] = { 201 to birthJson() }
        photoRoutesOk()
        putCode = 500
        val receipt = save()
        assertFalse(receipt.queued)
        assertTrue(receipt.photoPending)
        assertEquals(1, retries)
        assertEquals(listOf("foto-1"), store.photos.keys.toList())

        putCode = 200
        runBlocking { uploader.uploadPending("usuario-1") }
        assertTrue(store.photos.isEmpty())
    }

    @Test fun uploaderHandlesEveryAnswerOfTheSignature() {
        val pending = PendingBirthPhoto("foto-1", "parto-1", "usuario-1", photo.path, photo.sha256, photo.sizeBytes)
        routes["POST /fotos/foto-1/confirmar"] = { 200 to """{"foto_id":"foto-1","estado_subida":"subida","subida_en":null}""" }
        fun firma(code: Int, body: String) { routes["POST /fotos/firma"] = { code to body } }

        firma(409, """{"codigo":"FOTO_YA_SUBIDA","detalle":"ya"}""")
        assertTrue(runBlocking { uploader.upload(pending) })
        firma(409, """{"codigo":"FOTO_YA_RECIBIDA","detalle":"llegó"}""")
        requests.clear()
        assertTrue(runBlocking { uploader.upload(pending) })
        assertEquals(listOf("POST /fotos/firma", "POST /fotos/foto-1/confirmar"), requests)
        // El parto todavía no llega al servidor (sigue en la cola): se queda pendiente.
        firma(404, """{"detail":"Foto no encontrada"}""")
        assertFalse(runBlocking { uploader.upload(pending) })
        assertEquals(listOf("foto-1"), store.photos.keys.toList())
        // Si el archivo ya no es el del hash registrado, no hay nada que subir.
        photoRoutesOk()
        files = mapOf(photo.path to "otra-foto".toByteArray())
        assertFalse(runBlocking { uploader.upload(pending) })
        assertTrue(store.photos.isEmpty())
        assertTrue(puts.isEmpty())
    }

    @Test fun repeatedPutThatAlreadyArrivedIsConfirmed() {
        photoRoutesOk()
        putCode = 400
        assertTrue(runBlocking { uploader.upload(PendingBirthPhoto("foto-1", "parto-1", "usuario-1", photo.path, photo.sha256, photo.sizeBytes)) })
    }
}
