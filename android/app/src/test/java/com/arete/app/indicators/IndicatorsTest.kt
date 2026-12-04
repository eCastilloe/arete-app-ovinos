package com.arete.app.indicators

import com.arete.app.data.model.IndicatorValue
import com.arete.app.data.model.Indicators
import com.arete.app.data.remote.IndicatorsApiService
import com.arete.app.data.remote.IndicatorsDto
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.IndicatorsUnavailableException
import com.arete.app.data.repository.RemoteIndicatorsRepository
import com.arete.app.ui.screens.indicators.IndicatorPeriod
import com.arete.app.ui.screens.indicators.calvingDetail
import com.arete.app.ui.screens.indicators.mortalityDetail
import com.arete.app.ui.screens.indicators.periodText
import com.arete.app.ui.screens.indicators.pregnancyDetail
import com.arete.app.ui.screens.indicators.prolificacyDetail
import com.arete.app.ui.screens.indicators.weightDetail
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.time.LocalDate

class IndicatorsTest {
    private fun value(v: Double?, text: String, n: Double, d: Int) = IndicatorValue(v, text, n, d)
    private val noData = value(null, "Sin datos", 0.0, 0)
    private fun indicators(mortality: IndicatorValue) = Indicators("r1", LocalDate.of(2026, 1, 1),
        LocalDate.of(2026, 11, 12), value(90.0, "90.0 %", 9.0, 10), value(88.9, "88.9 %", 8.0, 9),
        value(1.5, "1.50", 12.0, 8), mortality, value(17.5, "17.5 kg", 35.0, 2))

    // CA-10.4
    @Test fun fourPercentMortalityIsHighlightedAsAlert() {
        assertTrue(indicators(value(4.0, "4.0 %", 1.0, 25)).mortalityAlert)
    }
    @Test fun alertOnlyWhenMortalityExceedsThreePercent() {
        assertFalse(indicators(value(3.0, "3.0 %", 3.0, 100)).mortalityAlert)
        assertTrue(indicators(value(3.1, "3.1 %", 31.0, 1000)).mortalityAlert)
        assertFalse(indicators(value(0.0, "0.0 %", 0.0, 12)).mortalityAlert)
    }
    @Test fun theAlertUsesTheUnroundedProportion() {
        // 1 de 33 = 3.03 %: la API lo redondea a 3.0, pero supera el 3 % (CA-10.4).
        assertTrue(indicators(value(3.0, "3.0 %", 1.0, 33)).mortalityAlert)
        // 3 de 100 = 3 % exacto: no lo supera.
        assertFalse(indicators(value(3.0, "3.0 %", 3.0, 100)).mortalityAlert)
    }
    @Test fun noDataIsNeverAnAlert() {
        assertFalse(indicators(noData).mortalityAlert)
        assertFalse(noData.hasData)
    }

    @Test fun periodsMatchTheSelectorOptions() {
        val today = LocalDate.of(2026, 11, 12)
        assertEquals(LocalDate.of(2026, 1, 1) to today, IndicatorPeriod.THIS_YEAR.range(today))
        assertEquals(LocalDate.of(2025, 11, 13) to today, IndicatorPeriod.LAST_12_MONTHS.range(today))
        assertEquals(LocalDate.of(2026, 5, 13) to today, IndicatorPeriod.LAST_6_MONTHS.range(today))
        assertEquals(LocalDate.of(2026, 8, 13) to today, IndicatorPeriod.LAST_3_MONTHS.range(today))
    }
    @Test fun periodNeverStartsAfterItEnds() {
        listOf(LocalDate.of(2026, 1, 1), LocalDate.of(2028, 2, 29), LocalDate.of(2026, 12, 31)).forEach { today ->
            IndicatorPeriod.values().forEach { period ->
                val (from, to) = period.range(today)
                assertFalse("$period en $today", from.isAfter(to))
            }
        }
    }
    @Test fun twelveMonthsFromLeapDayStaysValid() {
        assertEquals(LocalDate.of(2027, 3, 1), IndicatorPeriod.LAST_12_MONTHS.range(LocalDate.of(2028, 2, 29)).first)
    }

    @Test fun parsesTheApiResponseOfHu50() {
        val json = """{"rancho_id":"r1","desde":"2026-01-01","hasta":"2026-11-12",
            "pct_prenez":{"valor":90.0,"texto":"90.0 %","numerador":9,"denominador":10},
            "pct_partos":{"valor":88.9,"texto":"88.9 %","numerador":8,"denominador":9},
            "prolificidad":{"valor":1.5,"texto":"1.50","numerador":12,"denominador":8},
            "pct_mortalidad_nac_destete":{"valor":null,"texto":"Sin datos","numerador":0,"denominador":0},
            "peso_promedio_destete_kg":{"valor":17.5,"texto":"17.5 kg","numerador":35,"denominador":2},
            "conteos":{"expuestas":10}}"""
        val model = Gson().fromJson(json, IndicatorsDto::class.java).toModel()
        assertEquals(LocalDate.of(2026, 11, 12), model.to)
        assertEquals("90.0 %", model.pregnancy.text)
        assertEquals(1.5, model.prolificacy.value!!, 0.0)
        assertNull(model.mortality.value)
        assertEquals("Sin datos", model.mortality.text)
        assertFalse(model.mortalityAlert)
    }

    @Test fun detailTextsShowTheCountsOrExplainTheMissingData() {
        assertEquals("Preñadas: 9 de 10 expuestas", pregnancyDetail(value(90.0, "90.0 %", 9.0, 10)))
        assertEquals("Paridas: 8 de 9 preñadas", calvingDetail(value(88.9, "88.9 %", 8.0, 9)))
        assertEquals("Crías nacidas: 12 · Partos: 8", prolificacyDetail(value(1.5, "1.50", 12.0, 8)))
        assertEquals("Crías muertas antes del destete: 1 de 12 nacidas", mortalityDetail(value(8.3, "8.3 %", 1.0, 12)))
        assertEquals("Destetes registrados: 2", weightDetail(value(17.5, "17.5 kg", 35.0, 2)))
        assertEquals("No hay hembras expuestas en este periodo", pregnancyDetail(noData))
        assertEquals("No hay hembras preñadas en este periodo", calvingDetail(noData))
        assertEquals("No hay partos en este periodo", prolificacyDetail(noData))
        assertEquals("No hay crías nacidas en este periodo", mortalityDetail(noData))
        assertEquals("No hay destetes registrados en este periodo", weightDetail(noData))
    }
    @Test fun rangeIsShownAsDayMonthYear() {
        assertEquals("Del 01/01/2026 al 12/11/2026", periodText(indicators(noData)))
    }

    // --- Repositorio remoto ---
    private val ranch = RanchAccessDto("r1", "Rancho 1", "productor", "server", true, true, true, false)
    private fun dto(ranchId: String = "r1") = Gson().fromJson("""{"rancho_id":"$ranchId","desde":"2026-01-01","hasta":"2026-11-12",
        "pct_prenez":{"valor":null,"texto":"Sin datos","numerador":0,"denominador":0},
        "pct_partos":{"valor":null,"texto":"Sin datos","numerador":0,"denominador":0},
        "prolificidad":{"valor":null,"texto":"Sin datos","numerador":0,"denominador":0},
        "pct_mortalidad_nac_destete":{"valor":4.0,"texto":"4.0 %","numerador":1,"denominador":25},
        "peso_promedio_destete_kg":{"valor":null,"texto":"Sin datos","numerador":0,"denominador":0}}""", IndicatorsDto::class.java)

    private fun api(block: (String, String, String) -> IndicatorsDto) = object : IndicatorsApiService {
        override suspend fun indicators(ranchId: String, from: String, to: String) = block(ranchId, from, to)
    }

    @Test fun readsTheActiveRanchWithTheChosenDates() = runBlocking {
        var asked = Triple("", "", "")
        val repo = RemoteIndicatorsRepository(api { r, f, t -> asked = Triple(r, f, t); dto() }, { listOf(ranch) })
        val result = repo.load(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 12))
        assertEquals(Triple("r1", "2026-01-01", "2026-11-12"), asked)
        assertTrue(result.mortalityAlert)
    }
    @Test fun rejectsAResponseFromAnotherRanch() = runBlocking {
        val repo = RemoteIndicatorsRepository(api { _, _, _ -> dto("r2") }, { listOf(ranch) })
        try { repo.load(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 12)); fail("Debe rechazar otro rancho") }
        catch (e: IndicatorsUnavailableException) {}
    }
    @Test fun noAssignedRanchMeansUnavailable() = runBlocking {
        val repo = RemoteIndicatorsRepository(api { _, _, _ -> dto() }, { emptyList() })
        try { repo.load(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 12)); fail("Sin rancho no hay indicadores") }
        catch (e: IndicatorsUnavailableException) {}
    }
    @Test fun forbiddenAndNotFoundBecomeUnavailable() = runBlocking {
        listOf(403, 404).forEach { code ->
            val repo = RemoteIndicatorsRepository(
                api { _, _, _ -> throw HttpException(Response.error<IndicatorsDto>(code, "{}".toResponseBody())) },
                { listOf(ranch) })
            try { repo.load(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 11, 12)); fail("HTTP $code") }
            catch (e: IndicatorsUnavailableException) {}
        }
    }
}
