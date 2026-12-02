package com.arete.app.data.local.entity

import androidx.room.Entity

/**
 * Copia del rancho activo para trabajar sin señal (HU-42, descarga inicial). Guarda las respuestas
 * de /razas y /ranchos/{id}/animales tal como llegan, una fila por usuario y rancho, para que
 * otra sesión del mismo celular no lea los datos de un rancho al que no tiene acceso.
 */
@Entity(tableName = "ranch_snapshots", primaryKeys = ["userId", "ranchId"])
data class RanchSnapshotEntity(
    val userId: String,
    val ranchId: String,
    val ranchName: String,
    val canEdit: Boolean,
    val breedsJson: String,     // lista de {id, nombre}
    val animalsJson: String,    // lista de animales con los mismos campos que GET /animales/{id}
    val savedAt: Long           // epoch en milisegundos de la descarga
)
