package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.WeaningApiService
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.ZoneId

/** Lo que la pantalla "Confirmar destete" necesita de la cría. */
data class WeaningContext(val animal: AnimalRecord, val ranchName: String, val sessionId: String)

/** [SENT_MOTHER_MAINTENANCE]: era la última cría pendiente y la madre pasó a Mantenimiento (CA-08.4). */
enum class WeaningResult { SENT, SENT_MOTHER_MAINTENANCE, SAVED_OFFLINE }

class WeaningException(val explanation: String, val reloadRequired: Boolean = false) : Exception(explanation)

interface WeaningRepository {
    suspend fun load(animalId: String): WeaningContext
    suspend fun save(context: WeaningContext, id: String, form: WeaningForm): WeaningResult
}

/** Cuerpo de POST /ranchos/{id}/destetes; el mismo viaja en la cola offline. */
fun weaningBody(id: String, lambId: String, form: WeaningForm): JsonObject = JsonObject().apply {
    addProperty("id", id)
    addProperty("cria_id", lambId)
    addProperty("fecha", requireNotNull(parseBirthDate(form.date)).toString())
    addProperty("peso_kg", requireNotNull(parseDecimal(form.weightKg)))
    addProperty("destino", requireNotNull(form.destination).code)
}

/**
 * HU-35: igual que el pesaje (HU-34). Guarda en línea primero y, solo si falta la red, deja el destete
 * en la cola del celular (HU-42) con el mismo id y cuerpo, para que un reintento no lo duplique.
 */
class RemoteWeaningRepository(
    private val detail: AnimalDetailRepository,
    private val api: WeaningApiService,
    private val queue: OfflineQueue,
    private val session: suspend () -> AuthSession?,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    // HU-14: confirma que el rancho activo sigue siendo el de la pantalla justo antes de enviar.
    private val beforeWrite: suspend () -> Unit = {},
    private val hasPending: suspend (String, String) -> Boolean = { _, _ -> false },
    private val onSaved: suspend (String) -> Unit = {}
) : WeaningRepository {
    private suspend fun sessionId(): String = session()?.takeUnless { it.isDemo }?.sessionId
        ?: throw WeaningException("El destete no está disponible en modo de prueba.", true)

    override suspend fun load(animalId: String): WeaningContext {
        val identity = sessionId()
        val found = try { detail.loadDetail(animalId) } catch (e: AnimalDetailNotFoundException) {
            throw WeaningException("La ficha no está disponible en esta sesión y rancho.", true)
        }
        val animal = found.animal
        if (found.isDemo) throw WeaningException("El destete no está disponible en modo de prueba.", true)
        if (!found.canCapture) throw WeaningException("No tienes permiso para registrar destetes.", true)
        if (animal.id != animalId || animal.situation != AnimalSituation.ACTIVE || animal.isDeleted || animal.isExternal)
            throw WeaningException("Este animal ya no está activo. Actualiza la ficha.", true)
        if (animal.form.category != AnimalCategory.SUCKLING)
            throw WeaningException("Esta cría ya no está en lactancia. Actualiza la ficha.", true)
        if (hasPending(animal.ranchId, animal.id))
            throw WeaningException("El destete de esta cría ya está guardado en el celular y pendiente de enviarse.", true)
        checkContext(identity)
        return WeaningContext(animal, found.ranchName, identity)
    }

    private suspend fun checkContext(expectedSessionId: String) {
        if (sessionId() != expectedSessionId) throw WeaningException("Tu sesión cambió. Vuelve a abrir la ficha.", true)
        try { beforeWrite() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw WeaningException("El rancho cambió. Vuelve a abrir la ficha.", true) }
    }

    private suspend fun dismissNotice(animalId: String) {
        try { onSaved(animalId) } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // El destete ya está confirmado o encolado. Un fallo del aviso no debe invitar a
            // repetir la escritura; el siguiente recorrido de HU-39 volverá a validar la cría.
        }
    }

    override suspend fun save(context: WeaningContext, id: String, form: WeaningForm): WeaningResult {
        checkContext(context.sessionId)
        val animal = context.animal
        if (!canWean(animal)) throw WeaningException("Esta cría ya no está en lactancia. Actualiza la ficha.", true)
        if (hasPending(animal.ranchId, animal.id))
            throw WeaningException("El destete de esta cría ya está guardado en el celular y pendiente de enviarse.", true)
        if (validateWeaning(form, animal, today()).isNotEmpty())
            throw WeaningException("Revisa el peso, la fecha y el destino.")
        val body = weaningBody(id, animal.id, form)
        checkContext(context.sessionId)
        val response = try { api.create(animal.ranchId, body) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!OfflineAnimalEditorRepository.isNetworkFailure(e)) throw WeaningException(UNCONFIRMED, true)
            // La red puede fallar después de salir de la sesión: no se encola para otro usuario.
            checkContext(context.sessionId)
            queue.enqueue(animal.ranchId, ENTITY, id, "crear", body)
            dismissNotice(animal.id)
            return WeaningResult.SAVED_OFFLINE
        }
        checkContext(context.sessionId)
        when (response.code()) {
            401 -> throw WeaningException("Tu sesión terminó. Vuelve a entrar.", true)
            403 -> throw WeaningException("Ya no tienes permiso para registrar destetes.", true)
            404 -> throw WeaningException("El animal ya no está disponible. Actualiza la ficha.", true)
            409 -> {
                val text = response.errorBody()?.string().orEmpty()
                // Un 409 no acredita el cuerpo ni la cría del intento anterior.
                if ("Ya existe un destete con ese id" in text) throw WeaningException(UNCONFIRMED, true)
                if ("ya fue destetada" in text) throw WeaningException("Esta cría ya fue destetada. Actualiza la ficha.", true)
                throw WeaningException("Esta cría ya no está en lactancia. Actualiza la ficha.", true)
            }
            422 -> throw WeaningException("El servidor rechazó los datos. Revisa el peso, la fecha y el destino; conservamos lo escrito.")
        }
        val result = response.body()
        if (!response.isSuccessful) throw WeaningException(UNCONFIRMED, true)
        if (response.code() != 201 || result == null || result.id != id || result.lambId != animal.id)
            throw WeaningException("La respuesta no confirma este destete. Actualiza la ficha.", true)
        dismissNotice(animal.id)
        return if (result.motherInMaintenance) WeaningResult.SENT_MOTHER_MAINTENANCE else WeaningResult.SENT
    }

    companion object {
        const val ENTITY = "destete"
        private const val UNCONFIRMED = "No pudimos confirmar el resultado. Actualiza la ficha antes de volver a destetar."
    }
}
