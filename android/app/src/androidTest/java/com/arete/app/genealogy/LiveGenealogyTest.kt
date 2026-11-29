package com.arete.app.genealogy

import androidx.test.platform.app.InstrumentationRegistry
import com.arete.app.AreteApplication
import com.arete.app.BuildConfig
import com.arete.app.data.model.GenealogyParent
import com.arete.app.data.remote.dto.AnimalDetailDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit opt-in, read-only Demo verification. Never creates/updates animals or births. */
class LiveGenealogyTest {
    @Test fun producerReadsFamily() = verifyFamily("producer")
    @Test fun workerReadsFamily() = verifyFamily("worker")

    private fun verifyFamily(role: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("liveGenealogy") == "true")
        require(BuildConfig.API_BASE_URL.startsWith("https://") && BuildConfig.API_BASE_URL == args.getString("apiUrl"))
        val expectedRanch = requireNotNull(args.getString("ranchId"))
        val expectedFolio = args.getString("animalFolio") ?: "AIR-2253"
        val app = (instrumentation.targetContext.applicationContext as AreteApplication).container
        val report = File(instrumentation.targetContext.filesDir, "hu23-live-$role.txt")
        // Replace an earlier report so a failed rerun cannot leave stale success evidence.
        report.writeText("HU-23 · $role · EN CURSO\nSolo lectura\n")
        runBlocking {
            try {
                app.authRepository.logout()
                app.authRepository.login(requireNotNull(args.getString("${role}Email")),
                    requireNotNull(args.getString("${role}Password"))).getOrThrow()
                val ranch = app.authRepository.getRanches().first()
                assertEquals(expectedRanch, ranch.ranchId)
                assertEquals("Rancho Demo", ranch.name)
                val page = app.animalApiService.animals(ranch.ranchId, 1, 1000, "todas")
                assertEquals(expectedRanch, page.ranchId)
                assertEquals(1, page.page)
                val candidate = page.items.single { it.folio == expectedFolio }
                assertEquals(expectedRanch, candidate.ranchId)
                assertFalse(candidate.isExternal)
                val source = app.animalApiService.animal(candidate.id)
                assertEquals(expectedRanch, source.ranchId)
                val family = app.genealogyRepository.load(candidate.id)
                assertEquals(expectedRanch, family.ranchId)
                assertEquals("Rancho Demo", family.ranchName)
                assertEquals(candidate.id, family.animal.id)
                assertEquals(expectedFolio, family.animal.folio)
                assertFalse(family.isDemo)
                verifyParent(source, family.mother, true)
                verifyParent(source, family.father, false)
                // Group identity is a real birth ID, never a label/date used as a made-up ID.
                assertEquals(family.births.size, family.births.map { it.id }.distinct().size)
                val groupedIds = mutableSetOf<String>()
                family.births.forEach { birth ->
                    assertTrue(birth.id.isNotBlank())
                    assertTrue(birth.children.isNotEmpty())
                    assertEquals(birth.children.size, birth.children.map { it.key }.distinct().size)
                    birth.children.forEach { child ->
                        assertEquals("${birth.id}:${child.order}", child.key)
                        if (child.bornAlive) assertNotNull(child.animal)
                        child.animal?.let { assertTrue(groupedIds.add(it.id)) }
                    }
                }
                assertTrue(family.births.zipWithNext().all { (first, second) -> !first.date.isBefore(second.date) })
                assertTrue(family.ungroupedChildren.none { it.id in groupedIds })
                assertEquals(family.ungroupedChildren.size, family.ungroupedChildren.map { it.id }.distinct().size)
                report.writeText(buildString {
                    appendLine("HU-23 · $role · APROBADO")
                    appendLine("Solo lectura · datos reales de Rancho Demo · isDemo=false")
                    appendLine("Animal: ${family.animal.folio}")
                    appendLine("Puede editar: ${ranch.canEdit} (no se exige para consultar)")
                    appendLine("Madre: ${family.mother.label} · enlace=${family.mother.animal != null}")
                    appendLine("Semental: ${family.father.label} · enlace=${family.father.animal != null}")
                    appendLine("Partos: ${family.births.size}")
                    appendLine("Crías agrupadas: ${family.births.sumOf { it.children.size }}")
                    appendLine("Crías sin parto asociado: ${family.ungroupedChildren.size}")
                    family.births.forEach { birth ->
                        appendLine("Parto ${birth.date}: ${birth.children.size} crías, ${birth.children.count { it.animal == null }} sin ficha")
                    }
                    appendLine("No se crearon ni modificaron registros. Cero partos no demuestra el caso de tres partos.")
                })
            } finally {
                app.authRepository.logout()
            }
        }
    }

    private fun verifyParent(source: AnimalDetailDto, parent: GenealogyParent, isMother: Boolean) {
        val id = if (isMother) source.motherId else source.fatherId
        val external = if (isMother) source.motherExternal else source.fatherExternal
        val folio = if (isMother) source.motherFolio else source.fatherFolio
        when {
            external -> {
                assertNull(parent.animal)
                assertTrue(parent.label.startsWith("Externo"))
                if (!folio.isNullOrBlank()) assertTrue(parent.label.contains(folio))
            }
            id == null -> {
                assertNull(parent.animal)
                assertEquals("Desconocido", parent.label)
            }
            else -> {
                assertEquals(id, parent.animal?.id)
                if (!folio.isNullOrBlank()) assertEquals(folio, parent.animal?.folio)
            }
        }
    }
}
