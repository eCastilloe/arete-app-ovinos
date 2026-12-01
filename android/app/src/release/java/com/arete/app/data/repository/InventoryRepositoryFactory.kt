package com.arete.app.data.repository

import com.arete.app.data.local.TokenStorage
import android.content.Context
import com.arete.app.data.remote.ApiService

object InventoryRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, tokenStorage: TokenStorage, apiService: ApiService, ranches: suspend () -> List<com.arete.app.data.remote.dto.RanchAccessDto>): InventoryRepository =
        RemoteInventoryRepository(apiService, ranches)
}

object AnimalEditorRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, tokenStorage: TokenStorage, remote: AnimalEditorRepository): AnimalEditorRepository = remote
}

object AnimalDetailRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, tokens: TokenStorage, remote: AnimalDetailRepository): AnimalDetailRepository = remote
}

object AnimalDischargeRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, tokens: TokenStorage, remote: AnimalDischargeRepository): AnimalDischargeRepository = remote
}
