package com.arete.app.birth

import com.arete.app.data.model.*
import java.time.LocalDate

/** Rancho de prueba del asistente de parto (HU-25). Hoy: 20 nov 2026. */
object BirthFixtures {
    val today: LocalDate = LocalDate.of(2026, 11, 20)
    const val RANCH = "rancho-1"

    fun animal(id: String, folio: String, sex: AnimalSex, situation: AnimalSituation = AnimalSituation.ACTIVE,
               birthDate: String = "10/01/2023", ranchId: String = RANCH, external: Boolean = false, breed: String = "Dorper") =
        AnimalRecord(id, ranchId, AnimalForm(folio = folio, sex = sex, birthDate = birthDate, breed = breed,
            category = if (sex == AnimalSex.FEMALE) AnimalCategory.EWE else AnimalCategory.STUD), situation = situation, isExternal = external)

    val mother = animal("m-101", "101", AnimalSex.FEMALE)
    val male = animal("m-287", "287", AnimalSex.MALE)
    val deadEwe = animal("m-55", "55", AnimalSex.FEMALE, AnimalSituation.DEAD)
    val soldStud = animal("m-90", "90", AnimalSex.MALE, AnimalSituation.SOLD)
    val externalStud = animal("ext-1", "EXT-1", AnimalSex.MALE, external = true)

    fun context(canCapture: Boolean = true) = BirthContext(RANCH, "Rancho de prueba", canCapture, mother,
        listOf(mother, male, deadEwe, soldStud, externalStud))

    val photo = BirthPhoto("/data/parto.jpg", 312_000, "a".repeat(64))

    fun validForm() = BirthForm(motherId = mother.id, motherFolio = "101", date = "18/11/2026", sireId = male.id,
        method = ConceptionMethod.INSEMINATION, lambs = listOf(LambDraft(AnimalSex.FEMALE, "3.2", "Blanco"), LambDraft(AnimalSex.MALE, "3,5")),
        photo = photo)
}
