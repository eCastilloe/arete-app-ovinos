package com.arete.app.data.repository

import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.*
import com.arete.app.data.remote.dto.RanchAccessDto
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.time.LocalDate
import java.time.ZoneId

interface AnimalDischargeRepository {
    suspend fun loadDischarge(animalId: String): DischargeContext
    suspend fun discharge(context: DischargeContext, discharge: AnimalDischarge)
}

class DischargeException(val explanation: String, val reloadRequired: Boolean = false) : Exception(explanation)

class RemoteAnimalDischargeRepository(
    private val readAnimal: suspend (String) -> AnimalRecord,
    private val api: DischargeApiService,
    private val ranches: suspend () -> List<RanchAccessDto>,
    private val session: suspend () -> AuthSession?,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) },
    // HU-14: confirma que el rancho activo sigue siendo el de la pantalla justo antes de enviar.
    private val beforeWrite: suspend () -> Unit = {}
) : AnimalDischargeRepository {
    private suspend fun sessionId(): String = session()?.takeUnless { it.isDemo }?.sessionId
        ?: throw DischargeException("Tu sesión cambió. Vuelve a entrar.", true)

    override suspend fun loadDischarge(animalId: String): DischargeContext {
        val identity = sessionId()
        // HU-14 entrega solo el rancho activo de esta pantalla.
        val ranch = ranches().firstOrNull() ?: throw DischargeException("No tienes un rancho asignado.", true)
        val animal = readAnimal(animalId)
        if (animal.id != animalId || animal.ranchId != ranch.ranchId || animal.isExternal || animal.isDeleted || identity != sessionId())
            throw DischargeException("La ficha no está disponible en esta sesión y rancho.", true)
        return DischargeContext(animal, ranch.name, ranch.canEdit, identity)
    }

    override suspend fun discharge(context: DischargeContext, discharge: AnimalDischarge) {
        if (sessionId() != context.sessionId) throw DischargeException("Tu sesión cambió. Vuelve a abrir la ficha.", true)
        val fresh = loadDischarge(context.animal.id)
        if (fresh.sessionId != context.sessionId || fresh.animal.ranchId != context.animal.ranchId)
            throw DischargeException("El rancho o la sesión cambió. Vuelve a abrir la ficha.", true)
        if (!fresh.canEdit) throw DischargeException("Ya no tienes permiso para dar de baja animales.", true)
        if (!fresh.canDischarge) throw DischargeException("Este animal ya no está activo. Actualiza la ficha.", true)
        val form = discharge.form
        if (validateDischarge(form, fresh.animal, today()).isNotEmpty())
            throw DischargeException("Revisa el motivo, la fecha y la causa de la baja.")
        if (sessionId() != context.sessionId) throw DischargeException("Tu sesión cambió. Vuelve a abrir la ficha.", true)
        val type = requireNotNull(form.type)
        val request = DischargeRequest(discharge.id, type.code, requireNotNull(parseBirthDate(form.date)).toString(),
            form.cause.trim().ifBlank { null }, form.notes.trim().ifBlank { null })
        try { beforeWrite() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw DischargeException("El rancho cambió. Vuelve a abrir la ficha.", true) }
        // A timeout may happen after the server committed. Never automatically POST again.
        val response = try { api.discharge(fresh.animal.id, request) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw DischargeException("No pudimos confirmar el resultado. Actualiza la ficha antes de intentar otra baja.", true) }
        if (sessionId() != context.sessionId) throw DischargeException("La sesión cambió durante el envío. Consulta la ficha al volver a entrar.", true)
        when (response.code()) {
            401 -> throw DischargeException("Tu sesión terminó. Vuelve a entrar.", true)
            403 -> throw DischargeException("Ya no tienes permiso para dar de baja animales.", true)
            404 -> throw DischargeException("El servidor no encontró el animal o el servicio de bajas. Actualiza la ficha e intenta más tarde.", true)
            409 -> throw DischargeException("El servidor encontró una baja previa o un conflicto. Actualiza la ficha; no se enviará otra baja automáticamente.", true)
            422 -> throw DischargeException("El servidor rechazó los datos. Revisa la fecha y la causa; conservamos lo escrito.")
        }
        if (!response.isSuccessful) {
            if (response.code() >= 500) throw DischargeException("No pudimos confirmar el resultado. Actualiza la ficha antes de intentar otra baja.", true)
            throw HttpException(response)
        }
        val result = response.body()
        val expectedSituation = when (type) { DischargeType.DEATH -> "muerto"; DischargeType.SALE -> "vendido"; DischargeType.CULL -> "desecho" }
        if (response.code() != 201 || result == null || result.id != discharge.id || result.animalId != fresh.animal.id ||
            result.tipo != type.code || result.fecha != request.fecha || result.situacion != expectedSituation)
            throw DischargeException("La respuesta no confirma esta baja. Actualiza la ficha antes de continuar.", true)
    }
}
