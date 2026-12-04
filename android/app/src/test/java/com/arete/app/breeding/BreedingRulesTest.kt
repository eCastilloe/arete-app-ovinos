package com.arete.app.breeding

import com.arete.app.birth.BirthFixtures
import com.arete.app.data.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BreedingRulesTest {
    private val today = BirthFixtures.today
    private val sires = listOf(BirthFixtures.male)
    private fun form(
        selected: Set<String> = setOf("m-101"), method: BreedingMethod = BreedingMethod.NATURAL, sireId: String? = "m-287",
        external: String = "", start: String = "10/11/2026", end: String = ""
    ) = BreedingForm(selected, method, sireId, external, start, end)

    @Test fun validFormHasNoErrors() = assertTrue(validateBreeding(form(), sires, today).isEmpty())

    @Test fun requiresAtLeastOneFemale() =
        assertTrue(BreedingField.FEMALES in validateBreeding(form(selected = emptySet()), sires, today))

    @Test fun rejectsMoreThanMaxFemales() =
        assertTrue(BreedingField.FEMALES in validateBreeding(form(selected = (1..201).map { "h$it" }.toSet()), sires, today))

    @Test fun sireAndExternalAreExclusive() =
        assertTrue(BreedingField.SIRE in validateBreeding(form(external = "Pajilla X"), sires, today))

    @Test fun externalSireAloneIsValid() =
        assertTrue(validateBreeding(form(sireId = null, external = "Pajilla X"), sires, today).isEmpty())

    @Test fun sireMustBeRanchMale() =
        assertTrue(BreedingField.SIRE in validateBreeding(form(sireId = "otro"), sires, today))

    @Test fun startDateCannotBeFutureOrInvalid() {
        assertTrue(BreedingField.START in validateBreeding(form(start = "21/11/2026"), sires, today))
        assertTrue(BreedingField.START in validateBreeding(form(start = "mañana"), sires, today))
    }

    @Test fun endDateOnlyForNaturalAndNotBeforeStart() {
        assertTrue(validateBreeding(form(end = "15/11/2026"), sires, today).isEmpty())
        assertTrue(BreedingField.END in validateBreeding(form(end = "01/11/2026"), sires, today))
        assertTrue(BreedingField.END in validateBreeding(form(method = BreedingMethod.INSEMINATION, end = "15/11/2026"), sires, today))
    }

    @Test fun eligibleListsFilterAndSort() {
        val records = listOf(BirthFixtures.mother, BirthFixtures.male, BirthFixtures.deadEwe, BirthFixtures.soldStud,
            BirthFixtures.externalStud, BirthFixtures.animal("m-100", "100", AnimalSex.FEMALE))
        assertEquals(listOf("100", "101"), eligibleFemales(records).map { it.form.folio })
        assertEquals(listOf("287"), eligibleSires(records).map { it.form.folio })
    }

    @Test fun probableBirthTextShowsWindow() {
        val event = BreedingEvent("e1", "m-101", "101", "MN", LocalDate.of(2026, 11, 10), null, "pendiente", "en_curso",
            LocalDate.of(2027, 4, 2), LocalDate.of(2027, 4, 10))
        assertEquals("Parto probable: 02/04/2027 al 10/04/2027", probableBirthText(event))
        assertEquals("Parto probable: 02/04/2027", probableBirthText(event.copy(windowEnd = event.windowStart)))
    }
}
