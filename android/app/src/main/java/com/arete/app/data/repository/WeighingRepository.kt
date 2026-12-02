package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.WeighingApiService
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.ZoneId

/** Lo que la pantalla "Pesar" necesita del animal; [history] es null si no se pudo leer (sin señal). */
data class WeighingContext(val animal: AnimalRecord, val ranchName: String, val sessionId: String,
                           val history: WeightHistory?)

enum class WeighingResult { SENT, SAVED_OFFLINE }

class WeighingException(val explanation: String, val reloadRequired: Boolean = false) : Exception(explanation)

interface WeighingRepository {
    suspend fun load(animalId: String): WeighingContext
    suspend fun save(context: WeighingContext, id: String, form: WeighingForm): WeighingResult
}

/** Cuerpo de POST /ranchos/{id}/pesajes; el mismo viaja en la cola offline. */
fun weighingBody(id: String, animalId: String, form: WeighingForm, sex: AnimalSex): JsonObject = JsonObject().apply {
    addProperty("id", id)
    addProperty("animal_id", animalId)
    addProperty("fecha", requireNotNull(parseBirthDate(form.date)).toString())
    addProperty("tipo", form.type.code)
    addProperty("peso_kg", requireNotNull(parseDecimal(form.weightKg)))
    if (sex == AnimalSex.MALE) parseDecimal(form.circumferenceCm)?.let { addProperty("circunferencia_testicular_cm", it) }
}

/**
 * HU-34: guarda en línea primero y, solo si falta la red, deja el pesaje en la cola del celular
 * (HU-42) con el mismo id y cuerpo, para que un reintento no lo duplique.
 */
class RemoteWeighingRepository(
    private val detail: AnimalDetailRepository,
    private val weights: AnimalWeightsRepository,
    private val api: WeighingApiService,
    private val queue: OfflineQueue,
    private val session: suspend () -> AuthSession?,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    // HU-14: confirma que el rancho activo sigue siendo el de la pantalla justo antes de enviar.
    private val beforeWrite: suspend () -> Unit = {}
) : WeighingRepository {
    private suspend fun sessionId(): String = session()?.takeUnless { it.isDemo }?.sessionId
        ?: throw WeighingException("El pesaje no está disponible en modo de prueba.", true)

    override suspend fun load(animalId: String): WeighingContext {
        val identity = sessionId()
        val found = try { detail.loadDetail(animalId) } catch (e: AnimalDetailNotFoundException) {
            throw WeighingException("La ficha no está disponible en esta sesión y rancho.", true)
        }
        val animal = found.animal
        if (found.isDemo) throw WeighingException("El pesaje no está disponible en modo de prueba.", true)
        if (!found.canCapture) throw WeighingException("No tienes permiso para registrar pesajes.", true)
        if (animal.id != animalId || animal.situation != AnimalSituation.ACTIVE || animal.isDeleted || animal.isExternal)
            throw WeighingException("Este animal ya no está activo. Actualiza la ficha.", true)
        // El historial solo ayuda a marcar hitos ya registrados; sin él, el servidor decide.
        val history = try { weights.loadWeights(animalId) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        return WeighingContext(animal, found.ranchName, identity, history)
    }

    override suspend fun save(context: WeighingContext, id: String, form: WeighingForm): WeighingResult {
        if (sessionId() != context.sessionId) throw WeighingException("Tu sesión cambió. Vuelve a abrir la ficha.", true)
        val animal = context.animal
        if (validateWeighing(form, animal, today()).isNotEmpty())
            throw WeighingException("Revisa el peso, la fecha y la circunferencia.")
        val body = weighingBody(id, animal.id, form, animal.form.sex)
        try { beforeWrite() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw WeighingException("El rancho cambió. Vuelve a abrir la ficha.", true) }
        val response = try { api.create(animal.ranchId, body) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!OfflineAnimalEditorRepository.isNetworkFailure(e)) throw WeighingException(UNCONFIRMED, true)
            queue.enqueue(animal.ranchId, ENTITY, id, "crear", body)
            return WeighingResult.SAVED_OFFLINE
        }
        when (response.code()) {
            401 -> throw WeighingException("Tu sesión terminó. Vuelve a entrar.", true)
            403 -> throw WeighingException("Ya no tienes permiso para registrar pesajes.", true)
            404 -> throw WeighingException("El animal ya no está disponible. Actualiza la ficha.", true)
            409 -> {
                val detail = response.errorBody()?.string().orEmpty()
                // El mismo id ya existe: un intento anterior sí llegó y el pesaje ya está guardado.
                if ("Ya existe un pesaje con ese id" in detail) return WeighingResult.SENT
                if ("ya tiene un pesaje" in detail) throw WeighingException("Este animal ya tiene un pesaje de ese tipo.")
                throw WeighingException("El animal ya no está disponible. Actualiza la ficha.", true)
            }
            422 -> throw WeighingException("El servidor rechazó los datos. Revisa el peso, la fecha y la circunferencia; conservamos lo escrito.")
        }
        val result = response.body()
        if (!response.isSuccessful) throw WeighingException(UNCONFIRMED, true)
        if (response.code() != 201 || result == null || result.id != id || result.animalId != animal.id)
            throw WeighingException("La respuesta no confirma este pesaje. Actualiza la ficha.", true)
        return WeighingResult.SENT
    }

    companion object {
        const val ENTITY = "pesaje"
        private const val UNCONFIRMED = "No pudimos confirmar el resultado. Actualiza la ficha antes de volver a pesar."
    }
}
