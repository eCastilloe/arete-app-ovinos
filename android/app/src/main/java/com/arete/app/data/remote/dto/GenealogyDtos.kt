package com.arete.app.data.remote.dto

import com.google.gson.annotations.SerializedName

// Nullable wire fields let the repository reject incomplete JSON instead of displaying defaults.
data class GenealogyBirthSummaryDto(
    @SerializedName("id") val id: String? = null,
    @SerializedName("madre_id") val motherId: String? = null,
    @SerializedName("fecha_parto") val date: String? = null,
    @SerializedName("crias_nacidas") val bornCount: Int? = null,
    @SerializedName("crias_vivas") val liveCount: Int? = null
)

data class GenealogyBirthDto(
    @SerializedName("id") val id: String? = null,
    @SerializedName("rancho_id") val ranchId: String? = null,
    @SerializedName("madre_id") val motherId: String? = null,
    @SerializedName("fecha_parto") val date: String? = null,
    @SerializedName("crias_nacidas") val bornCount: Int? = null,
    @SerializedName("crias_vivas") val liveCount: Int? = null,
    @SerializedName("crias") val children: List<GenealogyChildDto>? = null
)

data class GenealogyChildDto(
    @SerializedName("orden") val order: Int? = null,
    @SerializedName("sexo") val sex: String? = null,
    @SerializedName("nacio_vivo") val bornAlive: Boolean? = null,
    @SerializedName("cria_id") val animalId: String? = null
)
