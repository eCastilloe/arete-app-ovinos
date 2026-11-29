package com.arete.app.genealogy

import com.arete.app.auth.TEST_NOW
import com.arete.app.auth.testSession
import com.arete.app.auth.testUser
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.repository.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SessionGenealogyRepositoryTest {
    private val original = testSession().copy(userId = "test-user", ranches = testUser().ranches)
    private var current: AuthSession? = original
    private val snapshot = GenealogySnapshot("ranch-1", "Rancho de prueba",
        GenealogyAnimal("child", "C-01", AnimalSex.FEMALE, AnimalSituation.ACTIVE),
        GenealogyParent("Desconocida"), GenealogyParent("Desconocido"), emptyList())
    private var duringRead: () -> Unit = {}
    private val delegate = object : GenealogyRepository {
        override suspend fun load(animalId: String): GenealogySnapshot { duringRead(); return snapshot }
    }
    private fun repository() = SessionGenealogyRepository(delegate, { current }, { TEST_NOW })

    @Test fun tokenRenewalWithinSameLoginKeepsTheFamily() = runTest {
        duringRead = { current = original.copy(accessToken = "new-access", refreshToken = "new-refresh") }
        assertEquals(snapshot, repository().load("child"))
    }

    @Test fun logoutOrAnotherLoginDiscardsAnInflightResponse() = runTest {
        for (replacement in listOf(null, original.copy(sessionId = "another-login"), original.copy(userId = "another-user"))) {
            current = original
            duringRead = { current = replacement }
            assertThrows(GenealogyAccessException::class.java) { kotlinx.coroutines.runBlocking { repository().load("child") } }
        }
    }

    @Test fun ranchRemovalOrSelectionChangeDiscardsResponse() = runTest {
        for (ranches in listOf(emptyList(), original.ranches.reversed())) {
            current = original
            duringRead = { current = original.copy(ranches = ranches) }
            assertThrows(GenealogyAccessException::class.java) { kotlinx.coroutines.runBlocking { repository().load("child") } }
        }
    }

    @Test fun expiredDemoAndMissingSessionsNeverReadTheServer() = runTest {
        var reads = 0
        duringRead = { reads++ }
        for (session in listOf(null, AuthSession.demo(), original.copy(refreshExpiresAt = TEST_NOW))) {
            current = session
            assertThrows(GenealogyAccessException::class.java) { kotlinx.coroutines.runBlocking { repository().load("child") } }
        }
        assertEquals(0, reads)
    }
}
