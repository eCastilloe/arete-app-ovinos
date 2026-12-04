package com.arete.app.animal

import com.arete.app.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WeaningRulesTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val lamb = AnimalRecord("lamb", "ranch", AnimalForm(folio = "C-1", sex = AnimalSex.FEMALE,
        category = AnimalCategory.SUCKLING, birthDate = "01/09/2026"))
    private val ram = lamb.copy(form = lamb.form.copy(sex = AnimalSex.MALE))
    private fun form(kg: String = "18,5", date: String = "02/12/2026", destination: WeaningDestination? = WeaningDestination.FATTENING) =
        WeaningForm(destination, kg, date)

    @Test fun completeFormIsValid() = assertTrue(validateWeaning(form(), lamb, today).isEmpty())

    @Test fun onlyActiveSucklingLambsCanBeWeaned() {
        assertTrue(canWean(lamb))
        assertFalse(canWean(lamb.copy(form = lamb.form.copy(category = AnimalCategory.FATTENING))))
        assertFalse(canWean(lamb.copy(situation = AnimalSituation.SOLD)))
        assertFalse(canWean(lamb.copy(isDeleted = true)))
        assertFalse(canWean(lamb.copy(isExternal = true)))
    }

    @Test fun weightMustBePositiveUpTo200WithTwoDecimals() {
        listOf("", "0", "-3", "200,01", "abc", "18,555").forEach {
            assertTrue(it, WeaningField.WEIGHT in validateWeaning(form(kg = it), lamb, today))
        }
        listOf("0,5", "200", "18.5", "18,55").forEach {
            assertFalse(it, WeaningField.WEIGHT in validateWeaning(form(kg = it), lamb, today))
        }
    }

    @Test fun dateCannotBeFutureOrBeforeBirthOrMalformed() {
        assertTrue(WeaningField.DATE in validateWeaning(form(date = "03/12/2026"), lamb, today))
        assertTrue(WeaningField.DATE in validateWeaning(form(date = "31/08/2026"), lamb, today))
        assertTrue(WeaningField.DATE in validateWeaning(form(date = "hoy"), lamb, today))
        assertFalse(WeaningField.DATE in validateWeaning(form(date = "01/09/2026"), lamb, today))
    }

    @Test fun destinationIsRequiredAndReplacementIsFemaleOnly() {
        assertTrue(WeaningField.DESTINATION in validateWeaning(form(destination = null), lamb, today))
        assertTrue(validateWeaning(form(destination = WeaningDestination.REPLACEMENT), lamb, today).isEmpty())
        assertTrue(WeaningField.DESTINATION in validateWeaning(form(destination = WeaningDestination.REPLACEMENT), ram, today))
        assertEquals(listOf(WeaningDestination.FATTENING, WeaningDestination.SALE), destinationsFor(AnimalSex.MALE))
        assertEquals(WeaningDestination.entries, destinationsFor(AnimalSex.FEMALE))
    }

    @Test fun codesMatchTheApi() =
        assertEquals(listOf("engorda", "venta", "recria_reemplazo"), WeaningDestination.entries.map { it.code })
}
