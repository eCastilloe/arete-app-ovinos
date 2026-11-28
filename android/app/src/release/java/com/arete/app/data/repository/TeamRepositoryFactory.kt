package com.arete.app.data.repository

import android.content.Context
import com.arete.app.data.local.TokenStorage
import kotlinx.coroutines.CoroutineScope

object TeamRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, tokens: TokenStorage, remote: TeamRepository, scope: CoroutineScope): TeamRepository =
        SessionTeamRepository(tokens, remote, scope = scope)
}
