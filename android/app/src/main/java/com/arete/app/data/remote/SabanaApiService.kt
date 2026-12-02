package com.arete.app.data.remote

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/** HU-48: descarga de la Sábana (.xlsx). Las fechas son de nacimiento, en formato AAAA-MM-DD. */
interface SabanaApiService {
    @Streaming
    @GET("ranchos/{ranchId}/sabana")
    suspend fun export(
        @Path("ranchId") ranchId: String,
        @Query("desde") from: String?,
        @Query("hasta") to: String?,
        @Query("incluir_bajas") includeInactive: Boolean
    ): Response<ResponseBody>
}
