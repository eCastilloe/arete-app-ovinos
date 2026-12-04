package com.arete.app.alerts

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WeaningNotificationTargetTest {
    private val ranch = "00000000-0000-4000-8000-000000000001"
    private val lamb = "00000000-0000-4000-8000-000000000035"

    @Test fun incompleteOrMalformedNotificationIdsAreIgnored() {
        assertNull(WeaningNotificationTarget.fromIds(null, lamb))
        assertNull(WeaningNotificationTarget.fromIds(ranch, "../login"))
        assertNull(WeaningNotificationTarget.fromIds("1-1-1-1-1", lamb))
        assertEquals(WeaningNotificationTarget(ranch, lamb), WeaningNotificationTarget.fromIds(ranch, lamb))
    }

    @Test fun notificationsNeverChooseAnotherRanch() {
        val target = WeaningNotificationTarget(ranch, lamb)
        assertTrue(target.belongsTo(ranch))
        assertFalse(target.belongsTo(null))
        assertFalse(target.belongsTo("otro-rancho"))
    }

    @Test fun runnerAttachesTheSourceRanchAndCancelsAttendedWeaningWithoutRepeatingCachedData() = runBlocking {
        val zone = ZoneId.of("America/Mexico_City")
        val day = LocalDate.of(2026, 12, 3)
        var input = AlertInput(ranch, emptyList(), listOf(SucklingLamb(lamb, "C-35", day.minusDays(75), true, false)), AlertSettings(), zone)
        val shown = mutableListOf<Alert>()
        val cancelled = mutableListOf<String>()
        val presenter = object : AlertPresenter {
            override fun show(alert: Alert): Boolean { shown += alert; return true }
            override fun cancel(key: String) { cancelled += key }
        }
        val store = object : ShownAlertStore {
            private var values = emptyMap<String, LocalDate>()
            override fun shown() = values
            override fun replace(shown: Map<String, LocalDate>) { values = shown }
        }
        val runner = AlertRunner({ input }, store, presenter)
        runner.run(day.atStartOfDay(zone).toInstant())
        assertEquals(ranch, shown.single().ranchId)
        assertEquals(lamb, shown.single().animalId)
        runner.cancelForWeaning(lamb) { input = input.copy(lambs = emptyList()) }
        assertEquals(listOf("WEANING_DUE:$lamb"), cancelled)
        runner.run(day.plusDays(1).atStartOfDay(zone).toInstant())
        assertEquals(1, shown.size)
    }

    @Test fun removingTheCachedLambBeforeTheFirstNoticePreservesOtherAnimalsAndRanches() = runBlocking {
        val day = LocalDate.of(2026, 12, 3)
        val other = SucklingLamb("otra-cria", "C-36", day.minusDays(10), true, false)
        val initial = AlertInput(ranch, emptyList(), listOf(SucklingLamb(lamb, "C-35", day.minusDays(75), true, false), other), AlertSettings())
        val cache = object : AlertInputCache {
            val values = mutableMapOf(("usuario" to ranch) to initial, ("otro" to ranch) to initial)
            override fun save(userId: String, input: AlertInput) { values[userId to input.ranchId] = input }
            override fun load(userId: String, ranchId: String) = values[userId to ranchId]
        }
        val shown = mutableListOf<Alert>()
        val store = object : ShownAlertStore {
            override fun shown() = emptyMap<String, LocalDate>()
            override fun replace(shown: Map<String, LocalDate>) = Unit
        }
        val presenter = object : AlertPresenter {
            override fun show(alert: Alert): Boolean { shown += alert; return true }
            override fun cancel(key: String) = Unit
        }
        val runner = AlertRunner({ cache.load("usuario", ranch) }, store, presenter)
        runner.cancelForWeaning(lamb) { cache.removeWeaning("usuario", ranch, lamb) }
        runner.clear() // Cerrar y volver a abrir sesión tampoco revive la copia vieja.
        runner.run(day.atStartOfDay(initial.zone).toInstant())
        assertTrue(shown.isEmpty())
        assertEquals(listOf(other), cache.load("usuario", ranch)!!.lambs)
        assertEquals(initial, cache.load("otro", ranch))
    }
}
