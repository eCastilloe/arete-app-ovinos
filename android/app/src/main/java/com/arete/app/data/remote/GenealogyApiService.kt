package com.arete.app.data.remote

import com.arete.app.data.remote.dto.GenealogyBirthDto
import com.arete.app.data.remote.dto.GenealogyBirthSummaryDto
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

interface GenealogyApiService {
    @GET("ranchos/{ranchId}/partos")
    suspend fun births(@Path("ranchId") ranchId: String, @Query("pagina") page: Int,
        @Query("tamano") pageSize: Int = 50): List<GenealogyBirthSummaryDto>

    @GET("partos/{birthId}")
    suspend fun birth(@Path("birthId") birthId: String): GenealogyBirthDto
}
