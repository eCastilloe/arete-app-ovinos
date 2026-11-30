package com.arete.app.data.local

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/**
 * Identificador de esta instalación para POST /sync/push (HU-41 lo liga al usuario).
 * Se crea una sola vez; queda fuera del respaldo para que otro celular genere el suyo.
 */
class DeviceIdStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("dispositivo", Context.MODE_PRIVATE)

    @Synchronized
    fun get(): String = preferences.getString(KEY, null) ?: UUID.randomUUID().toString().also { id ->
        preferences.edit(commit = true) { putString(KEY, id) }
    }

    private companion object {
        const val KEY = "id"
    }
}
