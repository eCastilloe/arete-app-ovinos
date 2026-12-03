package com.arete.app.birth

import androidx.lifecycle.SavedStateHandle
import com.arete.app.data.model.*
import com.arete.app.data.remote.BirthApiService
import com.arete.app.data.repository.BirthDetailException
import com.arete.app.data.repository.BirthDetailRepository
import com.arete.app.data.repository.RemoteBirthDetailRepository
import com.arete.app.ui.screens.birth.BirthDetailViewModel
import com.arete.app.ui.screens.birth.BirthPhotoState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.time.LocalDate

/** HU-27: detalle del parto bloqueado, sus marcas y la foto con URL firmada. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthDetailTest {
    private val routes = mutableMapOf<String, () -> Pair<Int, String>>()
    private val requests = mutableListOf<String>()
    private val downloads = mutableListOf<String>()
    private var activeRanch: String? = "rancho-1"

    private val api: BirthApiService by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val key = "${chain.request().method} ${chain.request().url.encodedPath}"
            requests += key
            val (code, body) = routes[key]?.invoke() ?: (500 to "{}")
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("prueba")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        Retrofit.Builder().baseUrl("https://api.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(BirthApiService::class.java)
    }
    private val repository by lazy {
        RemoteBirthDetailRepository(api, { activeRanch }, { url -> downloads += url; "jpeg".toByteArray() },
            { id -> "/fotos/parto-$id.jpg".takeIf { id == "foto-1" } })
    }

    private fun birthJson(ranch: String = "rancho-1", status: String = "registrado", late: Boolean = false, photos: String =
        """[{"id":"foto-1","ruta":"x","mime":"image/jpeg","estado_subida":"subida"}]""") = """
        {"id":"parto-1","rancho_id":"$ranch","madre_id":"m-101","madre_folio":"101","fecha_parto":"2026-11-18",
         "tipo_parto":"gemelar","crias_nacidas":2,"crias_vivas":1,"estado":"$status","alta_extemporanea":$late,
         "evento_reproductivo_id":null,"bloqueado":true,"resumen":"1 cría viva — elegible para arete SINIIGA",
         "crias":[{"orden":2,"sexo":"M","nacio_vivo":false,"peso_nacimiento_kg":null,"cria_id":null,"folio":null},
                  {"orden":1,"sexo":"H","nacio_vivo":true,"peso_nacimiento_kg":3.2,"cria_id":"c1","folio":"101-261118-1"}],
         "fotos":$photos}
    """.trimIndent()

    private fun load() = runBlocking { repository.loadBirth("parto-1") }

    @Test fun readsTheLockedBirthWithItsLambsInOrder() {
        routes["GET /partos/parto-1"] = { 200 to birthJson() }
        val detail = load()
        assertEquals(LocalDate.of(2026, 11, 18), detail.date)
        assertEquals("101", detail.motherFolio)
        assertEquals(listOf(1, 2), detail.lambs.map { it.order })
        with(detail.lambs[0]) { assertEquals(AnimalSex.FEMALE, sex); assertTrue(alive); assertEquals(3.2, weightKg!!, 0.0); assertEquals("c1", lambId) }
        with(detail.lambs[1]) { assertEquals(AnimalSex.MALE, sex); assertFalse(alive); assertNull(lambId) }
        assertEquals(emptyList<String>(), detail.marks())
        assertEquals(listOf("foto-1"), detail.photoIds)
    }

    // CA de HU-27: marca 'Alta extemporánea' o 'Corregido' cuando aplique.
    @Test fun marksLateRegistrationCorrectedAndVoided() {
        routes["GET /partos/parto-1"] = { 200 to birthJson(status = "corregido", late = true) }
        assertEquals(listOf("Alta extemporánea", "Corregido"), load().marks())
        routes["GET /partos/parto-1"] = { 200 to birthJson(status = "anulado") }
        assertEquals(listOf("Anulado"), load().marks())
    }

    @Test fun birthOfAnotherRanchOrMissingIsNotShown() {
        routes["GET /partos/parto-1"] = { 200 to birthJson(ranch = "otro") }
        assertTrue(assertThrows(BirthDetailException::class.java) { load() }.notFound)
        routes["GET /partos/parto-1"] = { 404 to """{"detail":"Parto no encontrado"}""" }
        assertTrue(assertThrows(BirthDetailException::class.java) { load() }.notFound)
        routes["GET /partos/parto-1"] = { 500 to "{}" }
        assertFalse(assertThrows(BirthDetailException::class.java) { load() }.notFound)
    }

    // CA de HU-27: la foto se carga con URL firmada temporal.
    @Test fun photoIsDownloadedWithASignedUrl() = runBlocking {
        routes["GET /partos/parto-1"] = { 200 to birthJson() }
        routes["GET /fotos/foto-1/url"] = { 200 to """{"foto_id":"foto-1","url":"https://bucket.invalid/leer?token=5min","vence_en":"2026-12-02T18:00:00Z"}""" }
        val photo = repository.loadPhoto(load())
        assertTrue(photo is BirthDetailPhoto.Remote)
        assertArrayEquals("jpeg".toByteArray(), (photo as BirthDetailPhoto.Remote).bytes)
        assertEquals(listOf("https://bucket.invalid/leer?token=5min"), downloads)
    }

    // Mientras la foto se sube (HU-26) se muestra la copia del celular.
    @Test fun pendingPhotoShowsTheCopyOnThePhone() = runBlocking {
        routes["GET /partos/parto-1"] = { 200 to birthJson() }
        routes["GET /fotos/foto-1/url"] = { 409 to """{"codigo":"FOTO_PENDIENTE","detalle":"La foto todavía no se ha subido"}""" }
        assertEquals(BirthDetailPhoto.Pending("/fotos/parto-foto-1.jpg"), repository.loadPhoto(load()))
        assertTrue(downloads.isEmpty())
    }

    @Test fun birthWithoutPhotoAndPhotoErrors() = runBlocking {
        routes["GET /partos/parto-1"] = { 200 to birthJson(photos = "[]") }
        assertEquals(BirthDetailPhoto.None, repository.loadPhoto(load()))
        routes["GET /partos/parto-1"] = { 200 to birthJson() }
        routes["GET /fotos/foto-1/url"] = { 500 to "{}" }
        val detail = load()
        assertThrows(BirthDetailException::class.java) { runBlocking { repository.loadPhoto(detail) } }
        Unit
    }

    // ViewModel: si la foto falla, el parto se sigue viendo y solo la foto se reintenta.
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun photoFailureKeepsTheBirthAndRetriesOnlyThePhoto() = runTest(dispatcher) {
        val detail = BirthDetail("parto-1", "rancho-1", "m-101", "101", LocalDate.of(2026, 11, 18), 1, 1,
            BirthStatus.REGISTERED, false, emptyList(), listOf("foto-1"))
        var births = 0
        var photos = 0
        val repo = object : BirthDetailRepository {
            override suspend fun loadBirth(birthId: String): BirthDetail { births++; assertEquals("parto-1", birthId); return detail }
            override suspend fun loadPhoto(detail: BirthDetail): BirthDetailPhoto {
                photos++
                if (photos == 1) throw IOException("sin señal")
                return BirthDetailPhoto.Remote(ByteArray(3))
            }
        }
        val model = BirthDetailViewModel(repo, SavedStateHandle(mapOf("birthId" to "parto-1")), dispatcher)
        advanceUntilIdle()
        assertEquals(detail, model.state.value.detail)
        assertEquals(BirthPhotoState.Error, model.state.value.photo)
        model.reloadPhoto()
        advanceUntilIdle()
        assertTrue(model.state.value.photo is BirthPhotoState.Shown)
        assertEquals(1, births)
        assertEquals(2, photos)
    }

    @Test fun notFoundShowsTheReason() = runTest(dispatcher) {
        val repo = object : BirthDetailRepository {
            override suspend fun loadBirth(birthId: String): BirthDetail =
                throw BirthDetailException("No encontramos este parto en el rancho activo.", notFound = true)
            override suspend fun loadPhoto(detail: BirthDetail) = BirthDetailPhoto.None
        }
        val model = BirthDetailViewModel(repo, SavedStateHandle(mapOf("birthId" to "parto-1")), dispatcher)
        advanceUntilIdle()
        assertNull(model.state.value.detail)
        assertEquals("No encontramos este parto en el rancho activo.", model.state.value.error)
    }
}
