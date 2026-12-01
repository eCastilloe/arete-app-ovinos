package com.arete.app.data.remote

import com.arete.app.data.model.*
import com.google.gson.annotations.SerializedName
import retrofit2.http.*

interface TeamApiService {
    @GET("ranchos/{ranchId}/encargados")
    suspend fun members(@Path("ranchId") ranchId: String): List<TeamMemberDto>
    @POST("ranchos/{ranchId}/encargados")
    suspend fun create(@Path("ranchId") ranchId: String, @Body member: CreateTeamMemberDto): TeamMemberDto
    @PATCH("ranchos/{ranchId}/encargados/{userId}")
    suspend fun update(@Path("ranchId") ranchId: String, @Path("userId") userId: String, @Body patch: TeamPermissionsDto): TeamMemberDto
}

data class TeamMemberDto(
    @SerializedName("usuario_id") val id: String,
    @SerializedName("nombre") val name: String,
    @SerializedName("email") val email: String,
    @SerializedName("puede_capturar") val capture: Boolean,
    @SerializedName("puede_editar") val edit: Boolean,
    @SerializedName("puede_exportar") val export: Boolean,
    @SerializedName("activo") val active: Boolean
) {
    fun toMember(ranchId: String) = TeamMember(id, ranchId, name, email, RanchPermissions(capture, edit, export), active)
}

// Never print or persist a create request: it contains a password.
class CreateTeamMemberDto(member: NewTeamMember) {
    @SerializedName("nombre") val name = member.name.trim()
    @SerializedName("email") val email = normalizedTeamEmail(member.email)
    @SerializedName("password") val password = member.password
    @SerializedName("puede_capturar") val capture = member.permissions.capture
    @SerializedName("puede_editar") val edit = member.permissions.edit
    @SerializedName("puede_exportar") val export = member.permissions.export
    override fun toString() = "CreateTeamMemberDto(redacted)"
}

data class TeamPermissionsDto(
    @SerializedName("puede_capturar") val capture: Boolean? = null,
    @SerializedName("puede_editar") val edit: Boolean? = null,
    @SerializedName("puede_exportar") val export: Boolean? = null,
    @SerializedName("activo") val active: Boolean? = null
)
