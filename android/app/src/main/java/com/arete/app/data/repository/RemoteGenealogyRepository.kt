package com.arete.app.data.repository

import com.arete.app.data.model.*
import com.arete.app.data.remote.AnimalApiService
import com.arete.app.data.remote.GenealogyApiService
import com.arete.app.data.remote.dto.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import retrofit2.HttpException
import java.io.IOException
import java.time.LocalDate

/** Read-only HU-17/HU-24 composition. No new endpoint or guessed birth grouping. */
class RemoteGenealogyRepository(
    private val animalApi: AnimalApiService,
    private val birthApi: GenealogyApiService,
    private val ranches: suspend () -> List<RanchAccessDto>
) : GenealogyRepository {
    override suspend fun load(animalId: String): GenealogySnapshot = try {
        // The active ranch of this visit (HU-14); a change during the read is reported as lost access.
        val ranch = ranches().firstOrNull() ?: throw NoAssignedRanchException()
        complete(ranch.ranchId.isNotBlank() && ranch.name.isNotBlank() && animalId.isNotBlank())
        val source = animalApi.animal(animalId)
        access(source.id == animalId && source.ranchId == ranch.ranchId && !source.isExternal)
        val animal = source.toAnimal()
        val records = loadAnimals(ranch.ranchId)
        val listedSource = records[source.id] ?: throw GenealogyIncompleteException()
        // A concurrent edit must not mix two versions of a family on one screen.
        complete(listedSource == source)
        val mother = parent(source.motherId, source.motherFolio, source.motherExternal, AnimalSex.FEMALE, source.id, records)
        val father = parent(source.fatherId, source.fatherFolio, source.fatherExternal, AnimalSex.MALE, source.id, records)
        val offspring = records.values.filter {
            !it.isExternal && if (animal.sex == AnimalSex.FEMALE) it.motherId == source.id else it.fatherId == source.id
        }.associateBy { it.id }
        complete(source.id !in offspring)

        val summaries = loadBirths(ranch.ranchId)
        val selected = if (animal.sex == AnimalSex.FEMALE) summaries.filter { it.motherId == source.id }
            else if (offspring.isNotEmpty()) summaries else emptyList()
        val grouped = mutableListOf<GenealogyBirth>()
        val seenChildren = mutableSetOf<String>()
        val groupedChildren = mutableSetOf<String>()
        for (summary in selected) {
            currentCoroutineContext().ensureActive()
            val birthId = requireNotNull(summary.id)
            val detail = birthApi.birth(birthId)
            access(detail.ranchId == ranch.ranchId)
            complete(detail.id == birthId && detail.motherId == summary.motherId && detail.date == summary.date &&
                detail.bornCount == summary.bornCount && detail.liveCount == summary.liveCount)
            val children = detail.children ?: throw GenealogyIncompleteException()
            complete(children.size == detail.bornCount && children.count { it.bornAlive == true } == detail.liveCount)
            val orders = mutableSetOf<Int>()
            val relevant = children.mapNotNull { child ->
                val order = child.order ?: throw GenealogyIncompleteException()
                val bornAlive = child.bornAlive ?: throw GenealogyIncompleteException()
                val sex = readSex(child.sex)
                complete(order in 1..5 && orders.add(order))
                val record = child.animalId?.let { id ->
                    complete(id.isNotBlank() && seenChildren.add(id))
                    (records[id] ?: throw GenealogyIncompleteException()).also {
                        complete(!it.isExternal && it.motherId == detail.motherId && readSex(it.sex) == sex)
                    }
                }
                // HU-24 creates an animal only for a live birth; a stillbirth has no ficha.
                complete(!bornAlive || record != null)
                if (animal.sex == AnimalSex.MALE && record?.id !in offspring) null
                else {
                    record?.id?.let { groupedChildren.add(it) }
                    GenealogyChild("$birthId:$order", record?.toAnimal(), sex, bornAlive, order)
                }
            }.sortedBy { it.order }
            if (animal.sex == AnimalSex.FEMALE || relevant.isNotEmpty())
                grouped += GenealogyBirth(birthId, LocalDate.parse(detail.date), relevant)
        }
        GenealogySnapshot(ranch.ranchId, ranch.name, animal, mother, father,
            grouped.sortedWith(compareByDescending<GenealogyBirth> { it.date }.thenBy { it.id }),
            offspring.values.filter { it.id !in groupedChildren }.map { it.toAnimal() }
                .sortedWith(compareBy<GenealogyAnimal> { it.folio.lowercase() }.thenBy { it.id }))
    } catch (error: CancellationException) {
        throw error
    } catch (error: GenealogyAccessException) {
        throw error
    } catch (error: GenealogyIncompleteException) {
        throw error
    } catch (error: NoAssignedRanchException) {
        throw error
    } catch (error: RanchChangedException) {
        throw GenealogyAccessException()
    } catch (error: HttpException) {
        throw error
    } catch (error: IOException) {
        throw error
    } catch (error: Exception) {
        throw GenealogyIncompleteException(error)
    }

    private suspend fun loadAnimals(ranchId: String): Map<String, AnimalDetailDto> {
        val records = linkedMapOf<String, AnimalDetailDto>()
        var expectedTotal: Int? = null
        for (page in 1..MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val result = animalApi.animals(ranchId, page, ANIMAL_PAGE_SIZE, "todas")
            access(result.ranchId == ranchId)
            complete(result.page == page && result.total >= 0 && result.items.size <= ANIMAL_PAGE_SIZE)
            if (expectedTotal == null) expectedTotal = result.total
            complete(result.total == expectedTotal)
            for (record in result.items) {
                access(record.ranchId == ranchId)
                record.toAnimal()
                complete(records.put(record.id, record) == null)
            }
            complete(records.size <= result.total)
            if (records.size == result.total) return records
            complete(result.items.isNotEmpty())
        }
        throw GenealogyIncompleteException()
    }

    private suspend fun loadBirths(ranchId: String): List<GenealogyBirthSummaryDto> {
        val summaries = mutableListOf<GenealogyBirthSummaryDto>()
        val ids = mutableSetOf<String>()
        for (page in 1..MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val result = birthApi.births(ranchId, page, BIRTH_PAGE_SIZE)
            complete(result.size <= BIRTH_PAGE_SIZE)
            for (summary in result) {
                complete(!summary.id.isNullOrBlank() && ids.add(summary.id) && !summary.motherId.isNullOrBlank())
                LocalDate.parse(summary.date)
                complete(summary.bornCount != null && summary.bornCount in 1..5 && summary.liveCount != null &&
                    summary.liveCount in 0..requireNotNull(summary.bornCount))
            }
            summaries += result
            if (result.size < BIRTH_PAGE_SIZE) return summaries
        }
        throw GenealogyIncompleteException()
    }

    private fun parent(id: String?, folio: String?, external: Boolean, expectedSex: AnimalSex, sourceId: String,
        records: Map<String, AnimalDetailDto>): GenealogyParent {
        fun externalLabel(reference: String?) = "Externo" + reference?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        if (external) return GenealogyParent(externalLabel(folio))
        if (id == null) return GenealogyParent("Desconocido")
        complete(id.isNotBlank() && id != sourceId)
        val record = records[id] ?: throw GenealogyIncompleteException()
        if (record.isExternal) return GenealogyParent(externalLabel(record.folio))
        val animal = record.toAnimal()
        complete(animal.sex == expectedSex)
        return GenealogyParent(animal.folio, animal)
    }

    private fun AnimalDetailDto.toAnimal(): GenealogyAnimal {
        complete(id.isNotBlank() && folio.isNotBlank())
        val state = when (situation) {
            "activo" -> AnimalSituation.ACTIVE
            "vendido" -> AnimalSituation.SOLD
            "muerto" -> AnimalSituation.DEAD
            "desecho" -> AnimalSituation.CULLED
            "transferido" -> AnimalSituation.TRANSFERRED
            else -> throw GenealogyIncompleteException()
        }
        return GenealogyAnimal(id, folio, readSex(sex), state)
    }

    private fun readSex(value: String?): AnimalSex = when (value) {
        "H" -> AnimalSex.FEMALE
        "M" -> AnimalSex.MALE
        else -> throw GenealogyIncompleteException()
    }
    private fun complete(condition: Boolean) { if (!condition) throw GenealogyIncompleteException() }
    private fun access(condition: Boolean) { if (!condition) throw GenealogyAccessException() }

    private companion object {
        const val ANIMAL_PAGE_SIZE = 1000
        const val BIRTH_PAGE_SIZE = 50
        // A broken server must fail visibly rather than loop or silently truncate a genealogy.
        const val MAX_PAGES = 1000
    }
}
