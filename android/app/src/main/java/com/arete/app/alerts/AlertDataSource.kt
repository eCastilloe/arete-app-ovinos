package com.arete.app.alerts

import java.time.ZoneId

/** Lo que necesitan las reglas para un rancho: gestaciones abiertas, crías y parámetros. */
data class AlertInput(
    val ranchId: String,
    val births: List<ExpectedBirth>,
    val lambs: List<SucklingLamb>,
    val settings: AlertSettings,
    val zone: ZoneId = ZoneId.of("America/Mexico_City")   // parametros_rancho.zona_horaria
)

/**
 * De dónde salen los datos de los avisos. Las pantallas y el worker solo conocen esta
 * interfaz (igual que LectorArete), así que cambiar la fuente no toca las reglas.
 *
 * Fuente real: RemoteAlertDataSource (ventanas de HU-37, crías lactantes y parámetros del
 * rancho, con copia guardada para avisar sin internet).
 */
fun interface AlertDataSource {
    /** null cuando no hay sesión o no hay datos: no se muestra ningún aviso. */
    suspend fun load(): AlertInput?
}

class UnavailableAlertDataSource : AlertDataSource {
    override suspend fun load(): AlertInput? = null
}
