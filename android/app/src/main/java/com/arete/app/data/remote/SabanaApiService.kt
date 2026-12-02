package com.arete.app.data.remote

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/** HU-48: descarga la Sábana del rancho como .xlsx (24 columnas A–X). */
interface SabanaApiService {
    @Streaming
    @GET("ranchos/{ranchId}/sabana")
    suspend fun export(
        @Path("ranchId") ranchId: String,
        @Query("desde") from: String? = null,
        @Query("hasta") to: String? = null,
        @Query("incluir_bajas") includeInactive: Boolean = false
    ): Response<ResponseBody>
}
