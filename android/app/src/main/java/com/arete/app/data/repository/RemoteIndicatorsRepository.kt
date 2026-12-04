package com.arete.app.data.repository

import com.arete.app.data.model.Indicators
import com.arete.app.data.remote.IndicatorsApiService
import com.arete.app.data.remote.dto.RanchAccessDto
import retrofit2.HttpException
import java.time.LocalDate

/** Lee los indicadores del rancho activo; cualquier miembro del rancho puede consultarlos. */
class RemoteIndicatorsRepository(
    private val api: IndicatorsApiService,
    private val authorizedRanches: suspend () -> List<RanchAccessDto>
) : IndicatorsRepository {
    override suspend fun load(from: LocalDate, to: LocalDate): Indicators {
        val ranch = authorizedRanches().firstOrNull() ?: throw IndicatorsUnavailableException()
        val dto = try { api.indicators(ranch.ranchId, from.toString(), to.toString()) } catch (e: HttpException) {
            if (e.code() == 403 || e.code() == 404) throw IndicatorsUnavailableException()
            throw e
        }
        if (dto.ranchId != ranch.ranchId) throw IndicatorsUnavailableException()
        return dto.toModel()
    }
}
