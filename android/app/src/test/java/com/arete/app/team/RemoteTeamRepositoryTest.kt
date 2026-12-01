package com.arete.app.team

import com.arete.app.auth.MemorySessions
import com.arete.app.data.local.AuthSession
import com.arete.app.data.model.*
import com.arete.app.data.remote.*
import com.arete.app.data.remote.dto.RanchAccessDto
import com.arete.app.data.repository.*
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class RemoteTeamRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val ranch = RanchAccessDto("r1", "Rancho prueba", "productor", "propietario", true, true, true, true)
    private val session = AuthSession("access", "refresh", Long.MAX_VALUE, Long.MAX_VALUE, userId = "producer", ranches = listOf(ranch))
    private val sessions = MemorySessions(session)
    private val requests = mutableListOf<Request>()
    private val bodies = mutableListOf<String>()
    private var refreshCount = 0
    private var onRefresh: suspend () -> Unit = {}
    private var onRequest: () -> Unit = {}
    private var responseCode = 200
    private var responseBody = record()
    private fun record(active: Boolean = true) = """{"usuario_id":"u1","nombre":"Prueba","email":"test@example.test","puede_capturar":true,"puede_editar":false,"puede_exportar":false,"activo":$active}"""
    private fun repo(): RemoteTeamRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            bodies += Buffer().also { request.body?.writeTo(it) }.readUtf8()
            onRequest()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(responseCode).message("test")
                .body(responseBody.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://example.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(TeamApiService::class.java)
        return RemoteTeamRepository(api, sessions, { refreshCount++; onRefresh() }, scope)
    }
    private fun input() = NewTeamMember(" Prueba ", " TEST@EXAMPLE.TEST ", "only-test-secret", RanchPermissions(capture = true))
    @After fun close() { scope.cancel() }

    @Test fun listUsesAuthorizedRanchAndActiveFlag() = runBlocking {
        responseBody = "[${record(false)}]"
        val result = repo().loadTeam()
        assertEquals("/ranchos/r1/encargados", requests.single().url.encodedPath)
        assertEquals("r1", result.members.single().ranchId)
        assertFalse(result.members.single().active)
        assertFalse(result.isDemo)
        assertEquals(1, refreshCount)
    }
    @Test fun activeRanchChoosesTeamAndPermissionsOfThatRanch() = runBlocking {
        val second = RanchAccessDto("r2", "Rancho dos", "productor", "rancho", true, true, true, false)
        sessions.saveSession(session.copy(ranches = listOf(ranch, second), activeRanchId = "r2"))
        responseBody = "[${record()}]"
        assertEquals("r2", repo().currentAccess().ranchId)
        repo().loadTeam()
        assertEquals("/ranchos/r2/encargados", requests.single().url.encodedPath)
        // Si el rancho activo ya no está autorizado, se usa el primero, igual que la cabecera.
        sessions.saveSession(session.copy(ranches = listOf(ranch, second), activeRanchId = "retirado"))
        assertEquals("r1", repo().currentAccess().ranchId)
    }
    @Test fun createSendsOnlyBackendFieldsAndNormalizesEmail() = runBlocking {
        val member = repo().create(input())
        val body = JsonParser.parseString(bodies.single()).asJsonObject
        assertEquals("POST", requests.single().method)
        assertEquals(setOf("nombre", "email", "password", "puede_capturar", "puede_editar", "puede_exportar"), body.keySet())
        assertEquals("test@example.test", body["email"].asString)
        assertEquals("Prueba", body["nombre"].asString)
        assertTrue(member.permissions.capture)
        assertFalse(member.toString().contains("only-test-secret"))
        assertFalse(CreateTeamMemberDto(input()).toString().contains("only-test-secret"))
    }
    @Test fun patchPermissionsNeverSendsVersionPasswordOrActive() = runBlocking {
        repo().updatePermissions("u1", RanchPermissions(false, true, false))
        val body = JsonParser.parseString(bodies.single()).asJsonObject
        assertEquals("PATCH", requests.single().method)
        assertEquals("/ranchos/r1/encargados/u1", requests.single().url.encodedPath)
        assertEquals(setOf("puede_capturar", "puede_editar", "puede_exportar"), body.keySet())
        assertFalse(body["puede_capturar"].asBoolean)
        assertTrue(body["puede_editar"].asBoolean)
    }
    @Test fun revokeSendsOnlyActiveFalse() = runBlocking {
        responseBody = record(false)
        assertFalse(repo().revoke("u1").active)
        assertEquals("{\"activo\":false}", bodies.single())
    }
    @Test fun duplicateEmailAndServerFieldErrorsHaveActionableMessages() = runBlocking {
        val repository = repo()
        responseCode = 409; responseBody = """{"codigo":"DUPLICADO","campo":"email"}"""
        try { repository.create(input()); fail() } catch (e: TeamValidationException) { assertEquals(setOf(TeamField.EMAIL), e.fields.keys) }
        responseCode = 422; responseBody = """{"detail":[{"loc":["body","password"]}]}"""
        try { repository.create(input()); fail() } catch (e: TeamValidationException) { assertEquals(setOf(TeamField.PASSWORD), e.fields.keys) }
        responseBody = """{"detail":"Rechazado"}"""
        try { repository.create(input()); fail() } catch (e: HttpException) { assertEquals(422, e.code()) }
    }
    @Test fun validationMatchesNameEmailAndPasswordBounds() = runBlocking {
        val invalid = NewTeamMember("a", "x".repeat(112) + "@test.com", "short", RanchPermissions())
        try { repo().create(invalid); fail() } catch (e: TeamValidationException) { assertEquals(TeamField.entries.toSet(), e.fields.keys) }
        assertTrue(requests.isEmpty())
        assertTrue(validateNewMember(NewTeamMember("ab", "a@test.com", "12345678", RanchPermissions())).isEmpty())
        assertEquals(setOf(TeamField.NAME, TeamField.PASSWORD), validateNewMember(NewTeamMember("a".repeat(81), "a@test.com", "x".repeat(129), RanchPermissions())).keys)
    }
    @Test fun workerAndAssociationCannotCallTeamEndpoints() = runBlocking {
        for (role in listOf("encargado", "veterinario", "admin", "tecnico", "unknown")) {
            sessions.saveSession(session.copy(ranches = listOf(ranch.copy(role = role))))
            try { repo().loadTeam(); fail() } catch (_: RanchAccessDeniedException) { }
        }
        assertTrue(requests.isEmpty())
    }
    @Test fun associationAndVeterinarianRolesKeepRanchAccess() = runBlocking {
        val expected = listOf("admin" to RanchRole.ASSOCIATION, "tecnico" to RanchRole.ASSOCIATION,
            "veterinario" to RanchRole.WORKER, "encargado" to RanchRole.WORKER)
        for ((role, ranchRole) in expected) {
            sessions.saveSession(session.copy(ranches = listOf(ranch.copy(role = role))))
            val access = repo().currentAccess()
            assertEquals(ranchRole, access.role)
            assertTrue(access.allows(RanchAction.READ))
            assertFalse(access.allows(RanchAction.MANAGE_TEAM))
        }
        assertTrue(requests.isEmpty())
    }
    @Test fun authProfileRefreshCanRemoveProducerAccessBeforeRequest() = runBlocking {
        onRefresh = { sessions.saveSession(session.copy(ranches = emptyList())) }
        try { repo().loadTeam(); fail() } catch (_: RanchAccessDeniedException) { }
        assertTrue(requests.isEmpty())
    }
    @Test fun lateResponsesCannotCrossLoginOrRanchChanges() = runBlocking {
        responseBody = "[${record()}]"
        onRequest = { runBlocking { sessions.saveSession(session.copy(sessionId = "new-login")) } }
        try { repo().loadTeam(); fail() } catch (_: RanchAccessDeniedException) { }
        sessions.saveSession(session)
        onRequest = { runBlocking { sessions.saveSession(session.copy(ranches = listOf(ranch.copy(ranchId = "r2")))) } }
        try { repo().loadTeam(); fail() } catch (_: RanchAccessDeniedException) { }
    }
    @Test fun forbiddenAndMissingResponsesDoNotBecomeDemoOrSuccessfulSaves() = runBlocking {
        for (code in listOf(401, 403, 404)) {
            responseCode = code; responseBody = "{}"
            try { repo().updatePermissions("u1", RanchPermissions()); fail() } catch (_: RanchAccessDeniedException) { }
        }
        responseCode = 500
        try { repo().loadTeam(); fail() } catch (e: HttpException) { assertEquals(500, e.code()) }
    }
    @Test fun workerFlagsComeFromSessionAndReadingRemainsAvailable() = runBlocking {
        sessions.saveSession(session.copy(ranches = listOf(ranch.copy(role = "encargado", canCapture = false, canEdit = false, canExport = false))))
        val repository = repo()
        assertTrue(repository.currentAccess().allows(RanchAction.READ))
        assertFalse(repository.currentAccess().allows(RanchAction.CAPTURE))
        assertFalse(repository.currentAccess().allows(RanchAction.EDIT))
        assertFalse(repository.currentAccess().allows(RanchAction.EXPORT))
        sessions.saveSession(null)
        assertNull(repository.access.value)
        try { repository.currentAccess(); fail() } catch (_: RanchAccessDeniedException) { }
    }
    @Test fun demoSelectionUsesSessionFlagNotLegacyTokenString() = runBlocking {
        val remote = repo()
        val demo = object : TeamRepository by remote {
            override suspend fun currentAccess() = RanchAccess("demo", "Demo", "demo-ranch", "Demo", RanchRole.PRODUCER, RanchPermissions(), true)
        }
        val selected = SessionTeamRepository(sessions, remote, demo, scope)
        sessions.saveSession(AuthSession.demo())
        assertTrue(selected.currentAccess().isDemo)
        sessions.saveSession(session.copy(accessToken = "demo-token"))
        assertFalse(selected.currentAccess().isDemo)
        assertEquals("r1", selected.currentAccess().ranchId)
    }
}
