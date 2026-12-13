package nl.lijstr.groups.invite

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.groups.group.GroupRepository
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Me
import nl.lijstr.identity.Permission
import nl.lijstr.identity.USERNAME_PATTERN
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.OffsetDateTime

data class InvitePreview(
    val group: GroupRef?,
    /** Where the link was mailed, to prefill the sign-up form. */
    val email: String?,
    val invitedBy: UserRef,
    val forExistingUser: Boolean,
    val expiresAt: OffsetDateTime,
)

data class AcceptInviteRequest(
    @field:NotBlank @field:Pattern(regexp = USERNAME_PATTERN) val username: String,
    @field:NotBlank @field:Size(max = 50) val displayName: String,
    @field:NotBlank @field:Email @field:Size(max = 254) val email: String,
    @field:NotBlank val password: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @field:Pattern(regexp = "nl|en")
    val uiLang: String = "nl",
)

@RestController
@Tag(name = "invites")
class InviteController(
    private val invites: InviteService,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
) {
    @GetMapping("/invites/{token}")
    @Operation(
        operationId = "getInvite",
        summary = "What an invite link is for; invite_invalid with a reason when it can't be used",
    )
    fun preview(
        @PathVariable token: String,
    ): InvitePreview {
        val (invite, group) = invites.preview(token)
        val inviter = users.refs(listOf(invite.createdBy)).single()
        return InvitePreview(group, invite.email, inviter, invite.forExistingUser, invite.expiresAt)
    }

    @PostMapping("/invites/{token}/accept")
    @Operation(operationId = "acceptInvite", summary = "Create an account with an invite; logs you in")
    fun accept(
        @PathVariable token: String,
        @Valid @RequestBody body: AcceptInviteRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me =
        invites.accept(
            token,
            NewAccountForInvite(body.username, body.displayName, body.email, body.password, body.uiLang),
            request,
            response,
        )

    @PostMapping("/invites/{token}/accept-existing")
    @Operation(
        operationId = "acceptInviteExisting",
        summary =
            "Use an invite with an existing account: the one you're logged in with, or (logged out) " +
                "the one matching login + password, which also brings back a deactivated account",
    )
    fun acceptExisting(
        @PathVariable token: String,
        @RequestBody(required = false) body: AcceptExistingRequest?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        currentUsers.current()?.let { return invites.acceptExisting(token, it.id) }
        val login = body?.login?.takeIf { it.isNotBlank() }
        val password = body?.password?.takeIf { it.isNotBlank() }
        if (login == null || password == null) throw ApiException(ErrorCode.UNAUTHENTICATED)
        return invites.acceptWithPassword(token, login, password, request, response)
    }
}

/** Only when logged out; ignored with a session. */
data class AcceptExistingRequest(
    val login: String? = null,
    val password: String? = null,
)

data class Invite(
    val id: Long,
    val url: String,
    val group: GroupRef?,
    val email: String?,
    val forExistingUser: Boolean,
    val createdAt: OffsetDateTime,
    val expiresAt: OffsetDateTime,
    val status: InviteStatus,
    val permissions: List<Permission>,
)

data class CreateInviteRequest(
    val groupId: Long? = null,
    /** When set, the link is mailed there. */
    @field:Email @field:Size(max = 254) val email: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val forExistingUser: Boolean = false,
    /** movies and/or shows, granted to the new account. */
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val permissions: List<Permission> = InviteService.INVITABLE.toList(),
)

@RestController
@Tag(name = "admin")
class AdminInviteController(
    private val invites: InviteService,
    private val repository: InviteRepository,
    private val groups: GroupRepository,
    private val currentUsers: CurrentUsers,
    private val clock: Clock,
) {
    @GetMapping("/admin/invites")
    @Operation(operationId = "adminListInvites")
    fun list(): List<Invite> {
        currentUsers.requirePermission(Permission.ADMIN)
        return repository.findAll().map(::view)
    }

    @PostMapping("/admin/invites")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "adminCreateInvite")
    fun create(
        @Valid @RequestBody body: CreateInviteRequest,
    ): Invite {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        return view(invites.create(admin.id, body.groupId, body.email, body.forExistingUser, body.permissions.toSet()))
    }

    @PostMapping("/admin/invites/{id}/revoke")
    @Operation(operationId = "adminRevokeInvite")
    fun revoke(
        @PathVariable id: Long,
    ): Invite {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        return view(invites.revoke(id, admin.id))
    }

    @PostMapping("/admin/invites/{id}/resend")
    @Operation(operationId = "adminResendInvite", summary = "Another 14 days, and mail it again when it has an address")
    fun resend(
        @PathVariable id: Long,
    ): Invite {
        currentUsers.requirePermission(Permission.ADMIN)
        return view(invites.resend(id))
    }

    private fun view(invite: InviteRow): Invite =
        Invite(
            id = invite.id,
            url = invites.url(invite),
            group = invite.groupId?.let { groups.findById(it)?.ref() },
            email = invite.email,
            forExistingUser = invite.forExistingUser,
            createdAt = invite.createdAt,
            expiresAt = invite.expiresAt,
            status = invite.status(OffsetDateTime.now(clock)),
            permissions = invite.permissions.sortedBy { it.ordinal },
        )
}
