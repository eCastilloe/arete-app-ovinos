package com.arete.app.data.repository

import com.arete.app.data.model.AnimalEditorContext
import com.arete.app.data.model.AnimalForm
import com.arete.app.data.model.AnimalRecord
import com.arete.app.data.model.validateAnimalForm
import com.arete.app.data.remote.dto.apiBody
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.ZoneId

/** El alta o la edición quedó en el buzón del celular; se enviará cuando haya señal (HU-42). */
class AnimalSavedOfflineException(val animalId: String) : Exception()

/**
 * Guardado "en línea primero" (HU-42): intenta la API como siempre y, solo si falla por
 * falta de red, deja la operación en la cola offline con el contexto con que se abrió la ficha.
 * Cada editor recibe su propia instancia, así que el contexto guardado es el de esa visita.
 */
class OfflineAnimalEditorRepository(
    private val remote: AnimalEditorRepository,
    private val queue: OfflineQueue,
    private val savePhoto: (String, String, String?) -> Unit = { _, _, _ -> },
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    /** Contexto armado con la copia guardada del rancho (descarga inicial); null si no hay copia. */
    private val savedContext: suspend (String?) -> AnimalEditorContext? = { null }
) : AnimalEditorRepository {
    private var loaded: Pair<String?, AnimalEditorContext>? = null

    override suspend fun loadEditor(animalId: String?): AnimalEditorContext = try {
        remote.loadEditor(animalId).also { loaded = animalId to it }
    } catch (e: Exception) {
        // Sin señal se reutiliza lo leído en esta visita o, si no, la copia guardada del rancho.
        if (!isNetworkFailure(e)) throw e
        cached(animalId) ?: savedContext(animalId)?.also { loaded = animalId to it } ?: throw e
    }

    override suspend fun save(animalId: String?, form: AnimalForm, expectedVersion: Int?): AnimalRecord = try {
        remote.save(animalId, form, expectedVersion)
    } catch (e: Exception) {
        val context = cached(animalId)
        if (!isNetworkFailure(e) || context == null) throw e
        enqueue(animalId, form, expectedVersion, context)
    }

    private fun cached(animalId: String?) = loaded?.takeIf { it.first == animalId }?.second

    /** Las mismas revisiones que hace el guardado en línea, pero con los datos ya cargados. */
    private suspend fun enqueue(animalId: String?, form: AnimalForm, expectedVersion: Int?,
                                context: AnimalEditorContext): Nothing {
        if (!context.canEdit) throw AnimalEditingDeniedException()
        if (animalId != null && (expectedVersion == null || context.existing?.version != expectedVersion)) throw AnimalEditConflictException()
        val errors = validateAnimalForm(form, context, today())
        if (errors.isNotEmpty()) throw AnimalValidationException(errors)
        val id = animalId ?: requireNotNull(form.clientId)
        // El cuerpo es idéntico al del POST/PATCH en línea, como pide el contrato de HU-41.
        val body = form.apiBody(context.breedIds.getValue(form.breed), expectedVersion)
        queue.enqueue(context.ranchId, ENTITY, id, if (animalId == null) "crear" else "actualizar", body, expectedVersion)
        savePhoto(context.ranchId, id, form.photoPath)
        throw AnimalSavedOfflineException(id)
    }

    companion object {
        const val ENTITY = "animal"

        /** Solo cuenta la falta de red; una sesión vencida u otro error se muestran como siempre. */
        fun isNetworkFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(5).any {
            it is UnknownHostException || it is ConnectException || it is SocketTimeoutException || it is NoRouteToHostException
        }
    }
}
