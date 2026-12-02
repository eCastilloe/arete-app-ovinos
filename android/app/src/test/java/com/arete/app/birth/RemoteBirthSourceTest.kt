package com.arete.app.birth

import com.arete.app.data.model.AnimalSex
import com.arete.app.data.model.BirthField
import com.arete.app.data.model.validateBirth
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.dto.*
import com.arete.app.data.repository.BirthException
import com.arete.app.data.repository.RanchSnapshot
import com.arete.app.data.repository.RemoteBirthSource
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.net.UnknownHostException
import java.time.Instant

/**
 * Revisión de #61: el asistente lee la madre y el rancho con permiso de LECTURA y decide la captura
 * con puede_capturar (HU-12), no con el permiso de edición.
 */
class RemoteBirthSourceTest {
    private fun animal(id: String, folio: String, sex: String, ranchId: String = "rancho-1", situation: String = "activo") =
        AnimalDetailDto(id = id, ranchId = ranchId, folio = folio, sex = sex, category = if (sex == "H") "vientre" else "semental",
            version = 1, breed = "Dorper", birthDate = "2022-03-02", situation = situation)

    private val mother = animal("m-101", "101", "H")
    private val stud = animal("m-287", "287", "M")
    private var offlineFailure: Exception? = null
    private var motherAnswer: () -> AnimalDetailDto = { mother }
    private val requests = mutableListOf<String>()

    private val api = object : AnimalApiService {
        override suspend fun breeds(): List<BreedDto> = error("no se usa")
        override suspend fun animals(ranchId: String, page: Int, pageSize: Int, situation: String): AnimalPageDto {
            requests += "animales $ranchId p$page"
            offlineFailure?.let { throw it }
            // Sin permiso de edición la lista igual se lee: puede_editar = false.
            return if (page == 1) AnimalPageDto(ranchId, "Rancho Uno", false, 2, 1, listOf(motherAnswer()).filter { it.ranchId == ranchId })
            else AnimalPageDto(ranchId, "Rancho Uno", false, 2, 2, listOf(stud))
        }
        override suspend fun animal(id: String): AnimalDetailDto {
            requests += "animal $id"
            offlineFailure?.let { throw it }
            return motherAnswer()
        }
        override suspend fun weights(id: String): WeightHistoryDto = error("no se usa")
        override suspend fun create(ranchId: String, animal: JsonObject): Response<AnimalDetailDto> = error("no se usa")
        override suspend fun update(id: String, animal: JsonObject): Response<AnimalDetailDto> = error("no se usa")
    }

    private fun ranch(capture: Boolean, edit: Boolean) =
        RanchAccessDto("rancho-1", "Rancho Uno", "encargado", "membresia", capture, edit, false, false)

    private fun source(capture: Boolean = true, edit: Boolean = false, team: Boolean = true,
                       snapshot: RanchSnapshot? = null) =
        RemoteBirthSource(api, { listOf(ranch(capture, edit)) }, { team },
            offline = { snapshot?.let { ranch(capture, edit) to it } })

    @Test fun captureWithoutEditCanRegisterBirthsWithTheWholeRanch() = runBlocking {
        val context = source(capture = true, edit = false).load("m-101")
        assertTrue(context.canCapture)
        assertEquals("101", context.mother.form.folio)
        assertEquals(listOf("287"), context.sires.map { it.form.folio })
        assertEquals(listOf("animal m-101", "animales rancho-1 p1", "animales rancho-1 p2"), requests)
        assertTrue(validateBirth(BirthFixtures.validForm().copy(sireId = "m-287"), context, BirthFixtures.today).isEmpty())
    }

    @Test fun editWithoutCaptureCannotRegisterBirths() = runBlocking {
        assertFalse(source(capture = false, edit = true).load("m-101").canCapture)
    }

    @Test fun teamPermissionMustAlsoAllowCapture() = runBlocking {
        assertFalse(source(capture = true, team = false).load("m-101").canCapture)
    }

    @Test fun animalOfAnotherRanchIsNotOffered() {
        motherAnswer = { animal("m-101", "101", "H", ranchId = "otro") }
        val error = assertThrows(BirthException::class.java) { runBlocking { source().load("m-101") } }
        assertEquals("No encontramos este animal en el rancho activo.", error.explanation)
        motherAnswer = { throw HttpException(Response.error<AnimalDetailDto>(404, "{}".toResponseBody(null))) }
        assertThrows(BirthException::class.java) { runBlocking { source().load("m-101") } }
    }

    @Test fun withoutSignalUsesTheSavedRanch() = runBlocking {
        offlineFailure = UnknownHostException("sin señal")
        val animals = listOf(mother, stud).map { Gson().toJsonTree(it).asJsonObject }
        val snapshot = RanchSnapshot("rancho-1", "Rancho Uno", false, emptyList(), animals, Instant.EPOCH)
        val context = source(snapshot = snapshot).load("m-101")
        assertEquals(AnimalSex.FEMALE, context.mother.form.sex)
        assertEquals(listOf("287"), context.sires.map { it.form.folio })
        assertTrue(context.canCapture)
    }

    @Test fun withoutSignalAndWithoutSavedRanchKeepsTheNetworkError() {
        offlineFailure = UnknownHostException("sin señal")
        assertThrows(UnknownHostException::class.java) { runBlocking { source().load("m-101") } }
    }

    @Test fun dischargedMotherIsReadSoTheMessageCanExplainIt() = runBlocking {
        motherAnswer = { animal("m-101", "101", "H", situation = "muerto") }
        val context = source().load("m-101")
        assertEquals("La 101 está dada de baja (Muerta). Solo se registran partos de hembras activas.",
            validateBirth(BirthFixtures.validForm(), context, BirthFixtures.today)[BirthField.MOTHER])
    }
}
