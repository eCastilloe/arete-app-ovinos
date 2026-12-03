package com.arete.app.animal

import com.arete.app.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class WeighingRulesTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val male = AnimalRecord("a", "r", AnimalForm(sex = AnimalSex.MALE, birthDate = "01/08/2026"))
    private val female = AnimalRecord("b", "r", AnimalForm(sex = AnimalSex.FEMALE, birthDate = "01/08/2026"))
    private fun form(kg: String, date: String = "02/12/2026", circ: String = "") =
        WeighingForm(WeighingType.CONTROL, kg, date, circ)

    @Test fun suggestsMilestoneOnlyWithinTenDaysAndNotRegistered() {
        assertEquals(WeighingType.CONTROL, suggestWeighingType(109, emptySet()))
        assertEquals(WeighingType.D120, suggestWeighingType(110, emptySet()))
        assertEquals(WeighingType.D120, suggestWeighingType(130, emptySet()))
        assertEquals(WeighingType.CONTROL, suggestWeighingType(131, emptySet()))
        assertEquals(WeighingType.D150, suggestWeighingType(140, emptySet()))
        assertEquals(WeighingType.D150, suggestWeighingType(160, emptySet()))
        assertEquals(WeighingType.CONTROL, suggestWeighingType(161, emptySet()))
        assertEquals(WeighingType.CONTROL, suggestWeighingType(120, setOf(WeighingType.D120)))
        assertEquals(WeighingType.CONTROL, suggestWeighingType(null, emptySet()))
    }

    @Test fun warnsFor120DaysAt105DaysOld() {   // CA-08.2
        assertEquals("Edad fuera de rango (±10 días)", ageWarning(WeighingType.D120, 105))
        assertNull(ageWarning(WeighingType.D120, 110))
        assertNull(ageWarning(WeighingType.D150, 160))
        assertEquals(AGE_WARNING, ageWarning(WeighingType.D150, 161))
        assertNull(ageWarning(WeighingType.CONTROL, 5))
        assertNull(ageWarning(WeighingType.EVALUATION, 900))
        // Sin fecha de nacimiento no hay aviso, igual que en la API.
        assertNull(ageWarning(WeighingType.D120, null))
    }

    @Test fun ageIsCountedOnTheFormDate() {
        val born = LocalDate.of(2026, 8, 1)
        assertEquals(105L, ageInDays(born, LocalDate.of(2026, 11, 14)))
        assertNull(ageInDays(born, LocalDate.of(2026, 7, 31)))
        assertNull(ageInDays(null, born))
    }

    @Test fun acceptsCommaOrDotAndValidatesLimits() {
        assertEquals(BigDecimal("28.5"), parseDecimal(" 28,5 "))
        assertTrue(validateWeighing(form("28,5"), male, today).isEmpty())
        listOf("", "0", "-1", "200.01", "28.555", "abc").forEach {
            assertTrue(it, WeighingField.WEIGHT in validateWeighing(form(it), male, today))
        }
        assertTrue(validateWeighing(form("200"), male, today).isEmpty())
        listOf("03/12/2026", "31/07/2026", "31/02/2026", "").forEach {
            assertTrue(it, WeighingField.DATE in validateWeighing(form("20", date = it), male, today))
        }
        listOf("0", "60", "25.55", "x").forEach {
            assertTrue(it, WeighingField.CIRCUMFERENCE in validateWeighing(form("20", circ = it), male, today))
        }
        assertTrue(validateWeighing(form("20", circ = "25,5"), male, today).isEmpty())
        // En hembras la circunferencia no aplica: no se valida ni se envía.
        assertTrue(validateWeighing(form("20", circ = "99"), female, today).isEmpty())
    }

    @Test fun registeredMilestonesComeFromHistory() {
        fun point(type: String) = WeightPoint(type, today, 20.0, 100)
        val history = WeightHistory(listOf(point("nacimiento"), point("d120"), point("control"), point("evaluacion")),
            emptyList(), null, null)
        assertEquals(setOf(WeighingType.D120, WeighingType.EVALUATION), registeredMilestones(history))
        assertEquals(emptySet<WeighingType>(), registeredMilestones(null))
    }
}
