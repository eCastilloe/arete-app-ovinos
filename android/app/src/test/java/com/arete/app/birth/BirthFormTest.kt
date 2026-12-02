package com.arete.app.birth

import com.arete.app.birth.BirthFixtures.context
import com.arete.app.birth.BirthFixtures.today
import com.arete.app.birth.BirthFixtures.validForm
import com.arete.app.data.model.*
import org.junit.Assert.*
import org.junit.Test

/** HU-25: reglas del asistente de parto que se revisan en el celular. */
class BirthFormTest {
    private fun errors(form: BirthForm, ctx: BirthContext = context()) = validateBirth(form, ctx, today)

    @Test fun completeBirthHasNoErrors() {
        assertEquals(emptyMap<String, String>(), errors(validForm()))
    }

    // CA-06.3
    @Test fun withoutPhotoTheBirthCannotBeSaved() {
        assertEquals("Toma la foto de las crías con la madre.", errors(validForm().copy(photo = null))[BirthField.PHOTO])
    }

    // CA-N01.3
    @Test fun photoOver500KbIsRejected() {
        val big = BirthFixtures.photo.copy(sizeBytes = MAX_BIRTH_PHOTO_BYTES + 1)
        assertNotNull(errors(validForm().copy(photo = big))[BirthField.PHOTO])
        assertNull(errors(validForm().copy(photo = big.copy(sizeBytes = MAX_BIRTH_PHOTO_BYTES)))[BirthField.PHOTO])
    }

    // CA-06.5: macho, animal de baja o fecha futura → mensaje claro.
    @Test fun maleMotherHasClearMessage() {
        val form = validForm().copy(motherId = BirthFixtures.male.id, motherFolio = "287")
        assertEquals("El 287 es macho. La madre debe ser una hembra.", errors(form)[BirthField.MOTHER])
    }

    @Test fun dischargedMotherHasClearMessage() {
        val form = validForm().copy(motherId = BirthFixtures.deadEwe.id, motherFolio = "55")
        assertEquals("La 55 está dada de baja (Muerto). Solo se registran partos de hembras activas.", errors(form)[BirthField.MOTHER])
    }

    @Test fun unknownFolioAndEmptyMother() {
        assertEquals("No encontramos el folio 999 en este rancho.", errors(validForm().copy(motherId = null, motherFolio = " 999 "))[BirthField.MOTHER])
        assertEquals("Elige la madre del parto.", errors(validForm().copy(motherId = null, motherFolio = ""))[BirthField.MOTHER])
    }

    @Test fun futureDateHasClearMessage() {
        assertEquals("La fecha del parto no puede ser futura.", errors(validForm().copy(date = "21/11/2026"))[BirthField.DATE])
        assertNull(errors(validForm().copy(date = "20/11/2026"))[BirthField.DATE])
    }

    // CA-06.2 / RN-03: un parto del mes anterior ya no se registra desde la app.
    @Test fun previousMonthIsOutsideTheWindow() {
        assertEquals("Fuera de la ventana de registro: solicita el alta a la Asociación.",
            errors(validForm().copy(date = "31/10/2026"))[BirthField.DATE])
        assertNull(errors(validForm().copy(date = "01/11/2026"))[BirthField.DATE])
    }

    @Test fun invalidOrBeforeMotherBirthDate() {
        assertEquals("Escribe la fecha del parto (dd/mm/aaaa).", errors(validForm().copy(date = "31/11/2026"))[BirthField.DATE])
        val young = BirthFixtures.mother.copy(form = BirthFixtures.mother.form.copy(birthDate = "15/11/2026"))
        val ctx = context().copy(mother = young, records = listOf(young))
        assertEquals("La fecha del parto debe ser posterior al nacimiento de la madre.",
            validateBirth(validForm().copy(date = "10/11/2026", sireId = null), ctx, today)[BirthField.DATE])
    }

    @Test fun sireMustBeAnActiveMaleOfTheRanch() {
        val ctx = context()
        assertEquals(listOf("287"), ctx.sires.map { it.form.folio })
        assertNull(errors(validForm().copy(sireId = null))[BirthField.SIRE])
        assertNotNull(errors(validForm().copy(sireId = BirthFixtures.soldStud.id))[BirthField.SIRE])
        assertNotNull(errors(validForm().copy(sireId = BirthFixtures.externalStud.id))[BirthField.SIRE])
        assertNotNull(errors(validForm().copy(sireId = BirthFixtures.mother.id))[BirthField.SIRE])
    }

    @Test fun lambCountAndWeightLimitsMatchTheApi() {
        assertNotNull(errors(validForm().copy(lambs = emptyList()))[BirthField.LAMBS])
        assertNotNull(errors(validForm().copy(lambs = List(6) { LambDraft() }))[BirthField.LAMBS])
        assertNull(errors(validForm().copy(lambs = List(5) { LambDraft() }))[BirthField.LAMBS])
        // Peso opcional; si se escribe, mayor a 0 y menor a 15 kg (CriaCrear). Acepta coma decimal.
        assertNull(errors(validForm().copy(lambs = listOf(LambDraft(weightKg = ""))))[BirthField.lambWeight(0)])
        assertNull(errors(validForm().copy(lambs = listOf(LambDraft(weightKg = "14,9"))))[BirthField.lambWeight(0)])
        listOf("0", "15", "-1", "abc").forEach { weight ->
            assertNotNull(weight, errors(validForm().copy(lambs = listOf(LambDraft(weightKg = weight))))[BirthField.lambWeight(0)])
        }
        assertNotNull(errors(validForm().copy(lambs = listOf(LambDraft(color = "x".repeat(41)))))[BirthField.lambColor(0)])
    }

    @Test fun findsMotherByFolioIgnoringCaseButNotExternals() {
        val ctx = context()
        assertEquals("m-101", ctx.byFolio(" 101 ")?.id)
        assertNull(ctx.byFolio("ext-1"))
        assertNull(ctx.byFolio(""))
    }

    // CA-06.1 y CA-06.6: tipo de parto automático y crías vivas en el resumen.
    @Test fun birthTypeSaveLabelAndLiveSummary() {
        assertEquals(listOf("Simple", "Gemelar", "Triple", "Cuádruple", "Quíntuple"), (1..5).map(::birthTypeLabel))
        assertEquals("Guardar parto de 1 cría", birthSaveLabel(1))
        assertEquals("Guardar parto de 2 crías", birthSaveLabel(2))
        assertEquals("4 crías vivas — elegibles para arete SINIIGA", liveLambsSummary(4))
        assertEquals("1 cría viva — elegible para arete SINIIGA", liveLambsSummary(1))
        assertEquals("Ninguna cría nació viva", liveLambsSummary(0))
        val form = validForm().copy(lambs = List(5) { LambDraft(alive = it < 3) })
        assertEquals(3, form.liveLambs)
    }

    @Test fun eachErrorLeadsToItsStep() {
        assertEquals(BirthStep.MOTHER, stepOf(BirthField.MOTHER))
        assertEquals(BirthStep.DATE_AND_SIRE, stepOf(BirthField.DATE))
        assertEquals(BirthStep.DATE_AND_SIRE, stepOf(BirthField.SIRE))
        assertEquals(BirthStep.LAMBS, stepOf(BirthField.lambWeight(2)))
        assertEquals(BirthStep.PHOTO, stepOf(BirthField.PHOTO))
    }
}
