package com.arete.app.sync

import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate

class OfflineAnimalEditorTest {
    private val form = AnimalForm(clientId = "00000000-0000-4000-8000-000000000042", folio = "HU42", breed = "Dorper",
        color = "Blanco", reason = EntryReason.INITIAL_REGISTRATION, birthDate = "02/03/2022")
    private val context = AnimalEditorContext("ranch-1", "Rancho", true, emptyList(),
        breeds = listOf("Dorper"), breedIds = mapOf("Dorper" to 42))

    private class Remote(val context: AnimalEditorContext) : AnimalEditorRepository {
        var failure: Exception? = null
        override suspend fun loadEditor(animalId: String?) = failure?.let { throw it } ?: context
        override suspend fun save(animalId: String?, form: AnimalForm, expectedVersion: Int?): AnimalRecord =
            failure?.let { throw it } ?: AnimalRecord(animalId ?: form.clientId!!, context.ranchId, form)
    }

    private val dao = MemoryPendingOperations()
    private fun editor(remote: Remote) =
        OfflineAnimalEditorRepository(remote, OfflineQueue(dao, userSessions(), {}), today = { LocalDate.of(2026, 11, 30) })

    @Test fun onlineSaveDoesNotTouchTheQueue() = runBlocking {
        val repo = editor(Remote(context))
        repo.loadEditor(null)
        assertEquals(form.clientId, repo.save(null, form, null).id)
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun withoutSignalTheNewAnimalIsQueuedWithItsClientId() = runBlocking {
        val remote = Remote(context)
        val repo = editor(remote)
        repo.loadEditor(null)
        remote.failure = UnknownHostException("sin señal")
        // El permiso vuelve a leer la ficha antes de guardar; sin red responde con lo ya cargado.
        assertSame(context, repo.loadEditor(null))
        val saved = runCatching { repo.save(null, form, null) }.exceptionOrNull()
        assertEquals(form.clientId, (saved as AnimalSavedOfflineException).animalId)
        val row = dao.rows.value.single()
        assertEquals("crear", row.operationType)
        assertEquals("animal", row.entityName)
        assertEquals(form.clientId, row.entityId)
        assertNull(row.baseVersion)
        val payload = JsonParser.parseString(row.payload).asJsonObject
        assertEquals(42, payload["raza_id"].asInt)
        assertEquals("registro_inicial", payload["motivo_ingreso"].asString)
    }

    @Test fun withoutSignalAnEditIsQueuedWithItsBaseVersion() = runBlocking {
        val existing = AnimalRecord("animal-7", "ranch-1", form.copy(reason = null), version = 4)
        val remote = Remote(context.copy(existing = existing))
        val repo = editor(remote)
        repo.loadEditor("animal-7")
        remote.failure = SocketTimeoutException()
        val saved = runCatching { repo.save("animal-7", form.copy(color = "Negro", reason = null), 4) }.exceptionOrNull()
        assertTrue(saved is AnimalSavedOfflineException)
        val row = dao.rows.value.single()
        assertEquals("actualizar", row.operationType)
        assertEquals("animal-7", row.entityId)
        assertEquals(4, row.baseVersion)
        assertEquals("Negro", JsonParser.parseString(row.payload).asJsonObject["color"].asString)
    }

    @Test fun offlineSaveStillValidatesAndChecksTheVersion() = runBlocking {
        val existing = AnimalRecord("animal-7", "ranch-1", form, version = 4)
        val remote = Remote(context.copy(existing = existing))
        val repo = editor(remote)
        repo.loadEditor("animal-7")
        remote.failure = UnknownHostException()
        assertTrue(runCatching { repo.save("animal-7", form, 3) }.exceptionOrNull() is AnimalEditConflictException)
        assertTrue(runCatching { repo.save("animal-7", form.copy(folio = ""), 4) }.exceptionOrNull() is AnimalValidationException)
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun otherFailuresAreNotQueued() = runBlocking {
        val remote = Remote(context)
        val repo = editor(remote)
        repo.loadEditor(null)
        remote.failure = IOException("La sesión expiró.")
        assertTrue(runCatching { repo.save(null, form, null) }.exceptionOrNull() !is AnimalSavedOfflineException)
        remote.failure = AnimalEditingDeniedException()
        assertTrue(runCatching { repo.save(null, form, null) }.exceptionOrNull() is AnimalEditingDeniedException)
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test fun theEditorCannotOpenOfflineFromScratch() = runBlocking {
        val repo = editor(Remote(context).apply { failure = UnknownHostException() })
        assertTrue(runCatching { repo.loadEditor(null) }.exceptionOrNull() is UnknownHostException)
    }
}
