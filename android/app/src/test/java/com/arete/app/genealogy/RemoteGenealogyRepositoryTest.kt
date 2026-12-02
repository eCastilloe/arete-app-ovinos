package com.arete.app.genealogy

import com.arete.app.data.model.AnimalSituation
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.GenealogyApiService
import com.arete.app.data.remote.dto.*
import com.arete.app.data.repository.*
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.HttpException

class RemoteGenealogyRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var animalApi: AnimalApiService
    private lateinit var birthApi: GenealogyApiService
    private val gson = Gson()
    // Reading must work for an encargado with no editing/capture/export permissions.
    private val ranch = RanchAccessDto("ranch", "Rancho", "encargado", "asignacion", false, false, false, false)
    private val mother = animal("mother", "79")
    private val father = animal("father", "312", sex = "M")

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        val retrofit = Retrofit.Builder().baseUrl(server.url("/"))
            .addConverterFactory(AnimalApiService.converterFactory()).build()
        animalApi = retrofit.create(AnimalApiService::class.java)
        birthApi = retrofit.create(GenealogyApiService::class.java)
    }

    @After fun tearDown() { server.shutdown() }

    private fun repository() = RemoteGenealogyRepository(animalApi, birthApi) { listOf(ranch) }
    private fun animal(id: String, folio: String = id, sex: String = "H", motherId: String? = null,
        fatherId: String? = null, situation: String = "activo") = AnimalDetailDto(
        id = id, ranchId = "ranch", folio = folio, sex = sex, category = if (sex == "H") "vientre" else "semental",
        version = 1, motherId = motherId, fatherId = fatherId, situation = situation)
    private fun child(id: String?, order: Int = 1, sex: String = "H", alive: Boolean = true) =
        GenealogyChildDto(order, sex, alive, id)
    private fun birth(id: String, date: String, children: List<GenealogyChildDto>, motherId: String = mother.id) =
        GenealogyBirthDto(id, "ranch", motherId, date, children.size, children.count { it.bornAlive == true }, children)
    private fun summary(birth: GenealogyBirthDto) = GenealogyBirthSummaryDto(
        birth.id, birth.motherId, birth.date, birth.bornCount, birth.liveCount)
    private fun enqueue(value: Any) { server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(gson.toJson(value))) }
    private fun page(records: List<AnimalDetailDto>, page: Int = 1, total: Int = records.size, ranchId: String = "ranch") =
        AnimalPageDto(ranchId, "Rancho", false, total, page, records)
    private fun fixture(source: AnimalDetailDto, records: List<AnimalDetailDto>, births: List<GenealogyBirthDto> = emptyList()) {
        enqueue(source)
        enqueue(page(records))
        enqueue(births.map(::summary))
        births.forEach(::enqueue)
    }
    private suspend inline fun <reified T : Throwable> fails(block: suspend () -> Unit) {
        try { block(); fail("Expected ${T::class.java.simpleName}") }
        catch (error: Throwable) { if (error !is T) throw error }
    }

    @Test fun followsParentsFromRealDtosWithoutEditingPermission() = runBlocking {
        val lamb = animal("lamb", motherId = mother.id, fatherId = father.id)
        fixture(lamb, listOf(lamb, mother, father))
        val result = repository().load(lamb.id)
        assertEquals(mother.id, result.mother.animal?.id)
        assertEquals(father.id, result.father.animal?.id)
        assertEquals("79", result.mother.label)
        assertEquals("ranch", result.ranchId)
        assertFalse(result.isDemo)
        assertEquals("/animales/lamb", server.takeRequest().path)
        val inventory = server.takeRequest()
        assertEquals("todas", inventory.requestUrl!!.queryParameter("situacion"))
        assertEquals("/ranchos/ranch/animales", inventory.requestUrl!!.encodedPath)
        assertEquals("/ranchos/ranch/partos?pagina=1&tamano=50", server.takeRequest().path)
    }

    @Test fun externalIdNeverBecomesLinkAndUnknownStaysText() = runBlocking {
        val lamb = animal("lamb").copy(motherId = "external-reference", motherFolio = "123", motherExternal = true)
        fixture(lamb, listOf(lamb))
        val result = repository().load(lamb.id)
        assertEquals("Externo · 123", result.mother.label)
        assertNull(result.mother.animal)
        assertEquals("Desconocido", result.father.label)
        assertNull(result.father.animal)
        assertEquals(3, server.requestCount)
    }

    @Test fun groupsThreeBirthsByIdentityAndKeepsSoldDeadAndStillbornChildren() = runBlocking {
        val alive = animal("a", motherId = mother.id)
        val sold = animal("b", motherId = mother.id, situation = "vendido")
        val dead = animal("c", motherId = mother.id, situation = "muerto")
        val births = listOf(
            birth("birth-a", "2025-01-01", listOf(child(alive.id))),
            birth("birth-b", "2026-01-01", listOf(child(sold.id))),
            birth("birth-c", "2026-01-01", listOf(child(dead.id), child(null, 2, "M", false))))
        fixture(mother, listOf(mother, alive, sold, dead), births)
        val result = repository().load(mother.id)
        assertEquals(listOf("birth-b", "birth-c", "birth-a"), result.births.map { it.id })
        assertEquals(AnimalSituation.SOLD, result.births[0].children.single().animal?.situation)
        assertEquals(AnimalSituation.DEAD, result.births[1].children[0].animal?.situation)
        assertNull(result.births[1].children[1].animal)
        assertFalse(result.births[1].children[1].bornAlive)
        assertTrue(result.ungroupedChildren.isEmpty())
    }

    @Test fun sireOnlyGetsHisIdentifiedChildrenAndDoesNotGuessStillbirthPaternity() = runBlocking {
        val his = animal("his", motherId = mother.id, fatherId = father.id)
        val another = animal("another", motherId = mother.id, fatherId = "different-sire")
        val births = listOf(birth("birth", "2026-01-01", listOf(child(his.id), child(another.id, 2), child(null, 3, "H", false))))
        fixture(father, listOf(father, mother, his, another), births)
        val result = repository().load(father.id)
        assertEquals(listOf(his.id), result.births.single().children.mapNotNull { it.animal?.id })
    }

    @Test fun relationWithoutBirthIsVisibleWithoutInventingDateOrBirthGroup() = runBlocking {
        val imported = animal("imported", motherId = mother.id, situation = "desecho")
        fixture(mother, listOf(mother, imported))
        val result = repository().load(mother.id)
        assertTrue(result.births.isEmpty())
        assertEquals(listOf(imported.id), result.ungroupedChildren.map { it.id })
    }

    @Test fun readsEveryAnimalAndBirthPageBeforeBuildingFamily() = runBlocking {
        val lamb = animal("lamb", motherId = mother.id)
        val filler = (1..999).map { animal("unrelated-$it") }
        val target = birth("target", "2026-02-01", listOf(child(lamb.id)))
        enqueue(mother)
        enqueue(page(listOf(mother) + filler, total = 1001))
        enqueue(page(listOf(lamb), page = 2, total = 1001))
        enqueue((1..50).map { GenealogyBirthSummaryDto("other-$it", "other-mother", "2025-01-01", 1, 1) })
        enqueue(listOf(summary(target)))
        enqueue(target)
        val result = repository().load(mother.id)
        assertEquals(lamb.id, result.births.single().children.single().animal?.id)
        val paths = (1..server.requestCount).map { server.takeRequest().path!! }
        assertTrue(paths.any { it.contains("/animales?pagina=2") })
        assertTrue(paths.any { it.contains("/partos?pagina=2") })
        assertEquals(1, paths.count { it.startsWith("/partos/") })
    }

    @Test fun rejectsSourceFromAnotherAuthorizedRanchInsteadOfSwitchingRanch() = runBlocking {
        enqueue(mother.copy(ranchId = "other-ranch"))
        val other = ranch.copy(ranchId = "other-ranch")
        val repo = RemoteGenealogyRepository(animalApi, birthApi) { listOf(ranch, other) }
        fails<GenealogyAccessException> { repo.load(mother.id) }
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectsCrossRanchInventoryAndBirthDetails() = runBlocking {
        enqueue(mother)
        enqueue(page(listOf(mother.copy(ranchId = "other"))))
        fails<GenealogyAccessException> { repository().load(mother.id) }
        val lamb = animal("lamb", motherId = mother.id)
        val detail = birth("birth", "2026-01-01", listOf(child(lamb.id)))
        enqueue(mother); enqueue(page(listOf(mother, lamb))); enqueue(listOf(summary(detail)))
        enqueue(detail.copy(ranchId = "other"))
        fails<GenealogyAccessException> { repository().load(mother.id) }
    }

    @Test fun rejectsDuplicateAnimalsAndChangingTotalAcrossPages() = runBlocking {
        enqueue(mother); enqueue(page(listOf(mother, mother)))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
        enqueue(mother); enqueue(page(listOf(mother), total = 2))
        enqueue(page(listOf(father), page = 2, total = 3))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
    }

    @Test fun rejectsRepeatedBirthAndRepeatedChildIdentity() = runBlocking {
        val lamb = animal("lamb", motherId = mother.id)
        val first = birth("first", "2026-01-01", listOf(child(lamb.id)))
        enqueue(mother); enqueue(page(listOf(mother, lamb))); enqueue(listOf(summary(first), summary(first)))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
        fixture(mother, listOf(mother, lamb), listOf(first, first.copy(id = "second")))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
    }

    @Test fun rejectsWrongBirthIdentityOrMotherOrDate() = runBlocking {
        val lamb = animal("lamb", motherId = mother.id)
        val expected = birth("birth", "2026-01-01", listOf(child(lamb.id)))
        for (bad in listOf(expected.copy(id = "wrong"), expected.copy(motherId = "wrong"), expected.copy(date = "2026-02-01"))) {
            enqueue(mother); enqueue(page(listOf(mother, lamb))); enqueue(listOf(summary(expected))); enqueue(bad)
            fails<GenealogyIncompleteException> { repository().load(mother.id) }
        }
    }

    @Test fun rejectsMissingFieldsAndUnknownValuesInsteadOfInventingDefaults() = runBlocking {
        enqueue(mother); enqueue(page(listOf(mother)))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("[{\"id\":\"birth\",\"madre_id\":\"mother\",\"fecha_parto\":\"2026-01-01\"}]"))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
        enqueue(mother.copy(sex = "unknown"))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
        enqueue(mother.copy(situation = "unknown"))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
    }

    @Test fun partialDetailFailureNeverReturnsSuccessfulTruncatedHistory() = runBlocking {
        val lamb = animal("lamb", motherId = mother.id)
        val detail = birth("birth", "2026-01-01", listOf(child(lamb.id)))
        enqueue(mother); enqueue(page(listOf(mother, lamb))); enqueue(listOf(summary(detail)))
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        fails<HttpException> { repository().load(mother.id) }
    }

    @Test fun preservesHttpStatusForSessionAccessAndServiceMessages() = runBlocking {
        for (status in listOf(401, 403, 404)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
            try { repository().load(mother.id); fail("Expected HTTP error") }
            catch (error: HttpException) { assertEquals(status, error.code()) }
        }
    }

    @Test fun missingParentOrChildDoesNotBecomeAnInventedUnknownRecord() = runBlocking {
        val orphan = mother.copy(motherId = "missing")
        enqueue(orphan); enqueue(page(listOf(orphan)))
        fails<GenealogyIncompleteException> { repository().load(orphan.id) }
        val detail = birth("birth", "2026-01-01", listOf(child("missing")))
        fixture(mother, listOf(mother), listOf(detail))
        fails<GenealogyIncompleteException> { repository().load(mother.id) }
    }

    @Test fun cancellationIsNotRewrittenAsNetworkError() = runBlocking {
        val cancellation = CancellationException("cancelled")
        val repo = RemoteGenealogyRepository(animalApi, birthApi) { throw cancellation }
        try { repo.load(mother.id); fail("Expected cancellation") }
        catch (actual: CancellationException) { assertSame(cancellation, actual) }
        assertEquals(0, server.requestCount)
    }

    @Test fun missingRanchUsesExistingNoAssignedRanchErrorWithoutRequest() = runBlocking {
        val repo = RemoteGenealogyRepository(animalApi, birthApi) { emptyList() }
        fails<NoAssignedRanchException> { repo.load(mother.id) }
        assertEquals(0, server.requestCount)
    }
}
