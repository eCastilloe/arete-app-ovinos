package com.arete.app.data.local

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/**
 * Identificador de dispositivo para POST /sync/push. HU-41 liga cada identificador al primer
 * usuario que sincroniza con él, así que se guarda uno por usuario: en un celular compartido
 * (productor y encargado) cada sesión envía su propia cola sin recibir 403.
 * Se crea una sola vez por usuario; queda fuera del respaldo para que otro celular genere el suyo.
 */
class DeviceIdStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("dispositivo", Context.MODE_PRIVATE)

    @Synchronized
    fun get(userId: String): String {
        val key = KEY_PREFIX + userId
        return preferences.getString(key, null) ?: UUID.randomUUID().toString().also { id ->
            preferences.edit(commit = true) { putString(key, id) }
        }
    }

    private companion object {
        const val KEY_PREFIX = "id_"
    }
}
