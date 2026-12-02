package com.arete.app.animal

import com.arete.app.data.model.weightTypeLabel
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.repository.AnimalWeightsRepository
import com.arete.app.data.repository.RemoteAnimalWeightsRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import java.time.LocalDate

class RemoteAnimalWeightsTest {
    private val requests = mutableListOf<String>()

    // CA-15.2: 3.2 kg al nacer y 17.0 kg al destete 60 días después → 0.230 kg/día.
    private val acceptanceExample = """
        {"animal_id":"a1","folio":"OV-101","fecha_nacimiento":"2026-06-01",
         "pesos":[{"tipo":"nacimiento","fecha":"2026-06-01","peso_kg":3.2,"edad_dias":0,"pesaje_id":null},
                  {"tipo":"destete","fecha":"2026-07-31","peso_kg":17.0,"edad_dias":60,"pesaje_id":"p1"}],
         "tramos":[{"desde_tipo":"nacimiento","desde_fecha":"2026-06-01","hasta_tipo":"destete",
                    "hasta_fecha":"2026-07-31","dias":60,"ganancia_kg":13.8,"gdp_kg_dia":0.23}],
         "resumen":{"gdp_nac_destete":0.23,"gdp_destete_150":null}}
    """.trimIndent()

    private fun repository(body: String, code: Int = 200): AnimalWeightsRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request().url.encodedPath
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://example.invalid/").client(client)
            .addConverterFactory(AnimalApiService.converterFactory()).build().create(AnimalApiService::class.java)
        return RemoteAnimalWeightsRepository(api)
    }

    @Test fun readsAcceptanceExampleFromWeightsEndpoint() = runBlocking {
        val history = repository(acceptanceExample).loadWeights("a1")!!
        assertEquals(listOf("/animales/a1/pesos"), requests)
        assertEquals(listOf("nacimiento", "destete"), history.points.map { it.type })
        assertEquals(LocalDate.of(2026, 7, 31), history.points[1].date)
        assertEquals(17.0, history.points[1].weightKg, 0.0)
        assertEquals(60, history.points[1].ageDays)
        with(history.segments.single()) {
            assertEquals(60, days)
            assertEquals(13.8, gainKg, 0.0)
            assertEquals(0.23, gdpKgPerDay!!, 0.0)
        }
        assertEquals(0.23, history.gdpBirthToWeaning!!, 0.0)
        assertNull(history.gdpWeaningTo150)
    }

    @Test fun sameDaySegmentHasNoGdpAndEmptyHistoryIsValid() = runBlocking {
        val sameDay = acceptanceExample.replace("\"gdp_kg_dia\":0.23", "\"gdp_kg_dia\":null")
        assertNull(repository(sameDay).loadWeights("a1")!!.segments.single().gdpKgPerDay)
        val empty = """{"animal_id":"a1","folio":"79","fecha_nacimiento":null,"pesos":[],"tramos":[],
            "resumen":{"gdp_nac_destete":null,"gdp_destete_150":null}}"""
        val history = repository(empty).loadWeights("a1")!!
        assertTrue(history.points.isEmpty())
        assertNull(history.gdpBirthToWeaning)
    }

    @Test fun rejectsHistoryOfAnotherAnimal() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { repository(acceptanceExample).loadWeights("otro") }
        }
    }

    @Test fun unreadableDateOrWeightIsAnErrorNotPartialData() {
        val badDate = acceptanceExample.replace("2026-07-31\",\"peso_kg\"", "31/07/2026\",\"peso_kg\"")
        assertThrows(Exception::class.java) { runBlocking { repository(badDate).loadWeights("a1") } }
        val badWeight = acceptanceExample.replace("\"peso_kg\":17.0", "\"peso_kg\":0")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository(badWeight).loadWeights("a1") } }
    }

    @Test fun serverErrorsPropagateSoTheScreenCanOfferRetry() {
        val error = assertThrows(HttpException::class.java) {
            runBlocking { repository("{\"detail\":\"No encontrado\"}", 404).loadWeights("a1") }
        }
        assertEquals(404, error.code())
    }

    @Test fun labelsForEveryWeightType() {
        assertEquals(listOf("Al nacer", "Destete", "120 días", "150 días", "Evaluación", "Control", "Pesaje"),
            listOf("nacimiento", "destete", "d120", "d150", "evaluacion", "control", "otro").map(::weightTypeLabel))
    }
}
