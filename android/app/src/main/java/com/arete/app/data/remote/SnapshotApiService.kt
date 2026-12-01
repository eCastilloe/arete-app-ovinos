package com.arete.app.data.remote

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Las mismas lecturas que usan el inventario, la ficha y el editor, pero sin convertir: la copia
 * local (HU-42) guarda el JSON tal cual para volver a leerlo con los DTO de siempre.
 */
interface SnapshotApiService {
    @GET("razas") suspend fun breeds(): JsonArray

    @GET("ranchos/{ranchId}/animales")
    suspend fun animals(@Path("ranchId") ranchId: String, @Query("pagina") page: Int,
        @Query("tamano") pageSize: Int = 1000, @Query("situacion") situation: String = "todas"): JsonObject
}
