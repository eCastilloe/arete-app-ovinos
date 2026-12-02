package com.arete.app.data.repository

import com.arete.app.data.model.*
import java.time.LocalDate
import java.time.ZoneId

/**
 * HU-25 · Asistente de parto. Las pantallas solo conocen esta interfaz: HU-26 la cumplirá con la API
 * (POST /ranchos/{id}/partos y la subida de la foto) sin tocar el asistente.
 */
interface BirthRepository {
    suspend fun loadBirth(motherId: String): BirthContext
    suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt
}

class BirthException(val explanation: String) : Exception(explanation)

/**
 * Implementación de HU-25: lee la madre y los animales del rancho activo con el mismo contexto del
 * editor (que ya respeta el rancho activo y los permisos), y simula el guardado: no envía ni guarda
 * nada. Solo se usa en debug (ver BirthRepositoryFactory) para no hacer creer a nadie que su parto
 * quedó registrado antes de HU-26.
 */
class SimulatedBirthRepository(
    private val readRanch: suspend (animalId: String) -> AnimalEditorContext,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) }
) : BirthRepository {
    override suspend fun loadBirth(motherId: String): BirthContext {
        val ranch = readRanch(motherId)
        val mother = ranch.existing?.takeIf { it.id == motherId && it.ranchId == ranch.ranchId }
            ?: throw BirthException("No encontramos este animal en el rancho activo.")
        return BirthContext(ranch.ranchId, ranch.ranchName, ranch.canEdit, mother,
            ranch.records.filter { it.ranchId == ranch.ranchId }, ranch.isDemo, simulatedSave = true)
    }

    override suspend fun save(context: BirthContext, birthId: String, form: BirthForm): BirthReceipt {
        if (!context.canCapture) throw BirthException("Solo tienes permiso de consulta en este rancho.")
        if (validateBirth(form, context, today()).isNotEmpty()) throw BirthException("Revisa los datos marcados antes de guardar.")
        val mother = requireNotNull(context.byId(form.motherId))
        return BirthReceipt(birthId, mother.form.folio, birthTypeLabel(form.lambs.size),
            form.lambs.size, form.liveLambs, simulated = true)
    }
}
