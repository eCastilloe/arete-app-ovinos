package com.arete.app.alerts

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

/** Rancho y usuario de la sesión para los avisos; null sin sesión real (o en modo demo). */
data class AlertScope(val userId: String, val ranchId: String)

/** Último dato bueno de cada usuario y rancho: con él la tarea diaria avisa sin internet (CA-21.3). */
interface AlertInputCache {
    fun save(userId: String, input: AlertInput)
    fun load(userId: String, ranchId: String): AlertInput?
}

/**
 * Fuente real de los avisos (HU-39 parte 2). Con red lee las ventanas de parto (HU-37), las crías
 * lactantes del rancho y los parámetros del rancho, y guarda el resultado. Sin red usa lo guardado:
 * las reglas vuelven a calcular con la fecha de hoy, así que el aviso llega aunque no haya señal.
 */
class RemoteAlertDataSource(
    private val scope: suspend () -> AlertScope?,
    private val api: AlertApiService,
    private val cache: AlertInputCache
) : AlertDataSource {
    override suspend fun load(): AlertInput? {
        val current = scope() ?: return null
        return try {
            fetch(current.ranchId).also { cache.save(current.userId, it) }
        } catch (e: CancellationException) { throw e
        } catch (e: HttpException) {
            // Sin acceso al rancho (o sesión vencida) no se muestra nada de él.
            if (e.code() in listOf(401, 403, 404)) return null
            cache.load(current.userId, current.ranchId) ?: throw e
        } catch (e: IOException) {
            cache.load(current.userId, current.ranchId) ?: throw e
        }
    }

    private suspend fun fetch(ranchId: String): AlertInput {
        val births = api.expectedBirths(ranchId).map {
            ExpectedBirth(it.eventId, it.eweId, it.folio, LocalDate.parse(it.windowStart), LocalDate.parse(it.windowEnd))
        }
        val lambs = mutableListOf<SucklingLamb>()
        var page = 1
        var read = 0
        while (true) {
            val result = api.animals(ranchId, page)
            check(result.ranchId == ranchId && result.page == page && result.items.all { it.ranchId == ranchId }) { "Página de otro rancho" }
            read += result.items.size
            // Al confirmar el destete la API cambia la categoría, así que las que siguen como
            // cria_lactante no están destetadas (CA-11.3). Sin fecha de nacimiento no hay edad que avisar.
            lambs += result.items.filter { it.category == "cria_lactante" && !it.isExternal && it.birthDate != null }.map {
                SucklingLamb(it.id, it.folio, LocalDate.parse(it.birthDate), isActive = it.situation == "activo", isWeaned = false)
            }
            if (read >= result.total || result.items.isEmpty()) break
            page++
        }
        val (settings, zone) = settings(ranchId)
        return AlertInput(ranchId, births, lambs, settings, zone)
    }

    /** Busca la fila del rancho en el pull; si no llega, se usan los valores por omisión de la BD. */
    private suspend fun settings(ranchId: String): Pair<AlertSettings, ZoneId> {
        var since = 0L
        repeat(MAX_PULL_PAGES) {
            val page = api.pull(ranchId, since)
            check(page.ranchId == ranchId) { "Pull de otro rancho" }
            page.tables?.get("parametros_rancho")?.firstOrNull { it.text("rancho_id") == ranchId }?.let { return parse(it) }
            if (!page.hasMore) return AlertSettings() to DEFAULT_ZONE
            since = page.until
        }
        return AlertSettings() to DEFAULT_ZONE
    }

    companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("America/Mexico_City")
        private const val MAX_PULL_PAGES = 40

        /** Un valor fuera de rango no debería llegar (la BD lo impide); si llega, se usa el de omisión. */
        fun parse(row: JsonObject): Pair<AlertSettings, ZoneId> {
            val defaults = AlertSettings()
            val notice = row.get("aviso_parto_dias_antes")?.takeUnless { it.isJsonNull }?.asInt ?: defaults.noticeDaysBeforeBirth
            val weaning = row.get("dias_alerta_destete")?.takeUnless { it.isJsonNull }?.asInt ?: defaults.weaningDays
            val settings = runCatching { AlertSettings(notice, weaning) }.getOrDefault(defaults)
            val zone = row.text("zona_horaria")?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: DEFAULT_ZONE
            return settings to zone
        }
    }
}

private fun JsonObject.text(key: String): String? = get(key)?.takeUnless { it.isJsonNull }?.asString

/** Caché en SharedPreferences, por usuario y rancho. Se borra con los datos de la app. */
class PreferencesAlertInputCache(context: Context) : AlertInputCache {
    private val preferences = context.applicationContext.getSharedPreferences("avisos_datos", Context.MODE_PRIVATE)
    override fun save(userId: String, input: AlertInput) {
        preferences.edit().putString(key(userId, input.ranchId), AlertInputJson.encode(input)).apply()
    }
    override fun load(userId: String, ranchId: String): AlertInput? =
        preferences.getString(key(userId, ranchId), null)?.let { AlertInputJson.decode(it) }?.takeIf { it.ranchId == ranchId }
    private fun key(userId: String, ranchId: String) = "$userId:$ranchId"
}

/** Formato guardado: fechas ISO y nombres explícitos, para que una versión nueva lo siga leyendo. */
object AlertInputJson {
    private data class Stored(val ranchId: String, val births: List<StoredBirth>, val lambs: List<StoredLamb>,
                              val noticeDays: Int, val weaningDays: Int, val zone: String)
    private data class StoredBirth(val eventId: String, val eweId: String, val folio: String, val start: String, val end: String)
    private data class StoredLamb(val lambId: String, val folio: String, val birthDate: String, val active: Boolean, val weaned: Boolean)

    fun encode(input: AlertInput): String = Gson().toJson(Stored(input.ranchId,
        input.births.map { StoredBirth(it.eventId, it.eweId, it.folio, it.windowStart.toString(), it.windowEnd.toString()) },
        input.lambs.map { StoredLamb(it.lambId, it.folio, it.birthDate.toString(), it.isActive, it.isWeaned) },
        input.settings.noticeDaysBeforeBirth, input.settings.weaningDays, input.zone.id))

    /** Un dato ilegible se descarta: es mejor no avisar que avisar algo equivocado. */
    fun decode(json: String): AlertInput? = runCatching {
        val stored = Gson().fromJson(json, Stored::class.java)
        AlertInput(stored.ranchId,
            stored.births.map { ExpectedBirth(it.eventId, it.eweId, it.folio, LocalDate.parse(it.start), LocalDate.parse(it.end)) },
            stored.lambs.map { SucklingLamb(it.lambId, it.folio, LocalDate.parse(it.birthDate), it.active, it.weaned) },
            AlertSettings(stored.noticeDays, stored.weaningDays), ZoneId.of(stored.zone))
    }.getOrNull()
}
