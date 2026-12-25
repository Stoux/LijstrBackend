package nl.lijstr.identity.admin

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.identity.AccountRequest
import nl.lijstr.identity.Accounts
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Permission
import nl.lijstr.identity.USERNAME_PATTERN
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.auth.SessionLogin
import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.identity.twofactor.TwoFactor
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.OffsetDateTime

data class AdminUser(
    val id: Long,
    val username: String,
    val displayName: String,
    val initials: String,
    val email: String,
    val permissions: List<Permission>,
    val deactivated: Boolean,
    val deactivatedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
    val lastSeenAt: OffsetDateTime?,
    val hasPassword: Boolean,
    val passkeyCount: Int,
    /** Two-step login with an authenticator app is on. */
    val twoFactor: Boolean,
    val groups: List<GroupRef>,
)

data class CreateUserRequest(
    @field:NotBlank @field:Pattern(regexp = USERNAME_PATTERN) val username: String,
    @field:NotBlank @field:Size(max = 50) val displayName: String,
    @field:NotBlank @field:Email @field:Size(max = 254) val email: String,
    /** Optional: without one the user sets it through a password reset. */
    val password: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val permissions: List<Permission> = emptyList(),
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @field:Pattern(regexp = "nl|en")
    val uiLang: String = "nl",
)

data class UpdateUserRequest(
    val permissions: List<Permission>? = null,
    val deactivated: Boolean? = null,
)

@RestController
@Tag(name = "admin")
class AdminUserController(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val directory: UserDirectory,
    private val accounts: Accounts,
    private val groups: UserGroupsLookup,
    private val sessionLogin: SessionLogin,
    private val audit: AuditLog,
    private val twoFactor: TwoFactor,
    private val mails: IdentityMails,
    private val clock: Clock,
) {
    @GetMapping("/admin/users")
    @Operation(operationId = "adminListUsers")
    fun list(): List<AdminUser> {
        currentUsers.requirePermission(Permission.ADMIN)
        val all = users.findAll()
        val permissions = users.permissionsOf(all.map { it.id })
        val initials = initials()
        return all.map { it.toAdmin(permissions[it.id].orEmpty(), initials) }
    }

    @PostMapping("/admin/users")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(operationId = "adminCreateUser")
    fun create(
        @Valid @RequestBody body: CreateUserRequest,
    ): AdminUser {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val id =
            accounts.create(
                AccountRequest(body.username, body.displayName, body.email, body.password, body.uiLang),
            )
        users.replacePermissions(id, body.permissions.toSet(), admin.id)
        return get(id)
    }

    @PatchMapping("/admin/users/{id}")
    @Transactional
    @Operation(
        operationId = "adminUpdateUser",
        summary = "Set permissions and (de)activate; deactivating ends their sessions",
    )
    fun update(
        @PathVariable id: Long,
        @RequestBody body: UpdateUserRequest,
    ): AdminUser {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val user = users.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (id == admin.id && (body.deactivated == true || body.permissions?.contains(Permission.ADMIN) == false)) {
            throw ApiException(ErrorCode.BAD_REQUEST, "You can't lock yourself out", "self")
        }
        body.permissions?.toSet()?.let { after ->
            val before = users.permissionsOf(id)
            users.replacePermissions(id, after, admin.id)
            if (before != after) {
                audit.record(
                    admin.id,
                    UserAudit.PERMISSIONS,
                    target(id),
                    UserAudit.perms(before),
                    UserAudit.perms(after),
                )
            }
        }
        when (body.deactivated) {
            true -> {
                if (user.active) {
                    users.setDeactivated(id, OffsetDateTime.now(clock))
                    sessionLogin.endAllSessions(user.username)
                    audit.record(admin.id, UserAudit.DEACTIVATE, target(id))
                }
            }

            false -> {
                if (!user.active) {
                    users.setDeactivated(id, null)
                    audit.record(admin.id, UserAudit.REACTIVATE, target(id))
                }
            }

            null -> {}
        }
        currentUsers.forget()
        return get(id)
    }

    @PostMapping("/admin/users/{id}/totp/reset")
    @Transactional
    @Operation(
        operationId = "adminResetTotp",
        summary = "Turn off someone's two-step login (lost phone); they get a mail and can turn it on again",
    )
    fun resetTotp(
        @PathVariable id: Long,
    ): AdminUser {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val user = users.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (twoFactor.disable(id)) {
            audit.record(admin.id, UserAudit.TOTP_RESET, target(id))
            val by = users.findById(admin.id)?.displayName ?: admin.username
            mails.securityNotice(user, SecurityChange.TOTP_RESET, by)
        }
        return get(id)
    }

    private fun target(id: Long) = AuditTarget("user", id)

    private fun get(id: Long): AdminUser {
        val user = users.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return user.toAdmin(users.permissionsOf(id), initials())
    }

    /** Unique across everyone, since the admin list shows them all side by side. */
    private fun initials(): Map<Long, String> =
        directory.refs(users.findAll().map { it.id }).associate {
            it.id to
                it.initials
        }

    private fun UserAccount.toAdmin(
        permissions: Set<Permission>,
        initials: Map<Long, String>,
    ) = AdminUser(
        id = id,
        username = username,
        displayName = displayName,
        initials = initials[id].orEmpty(),
        email = email,
        permissions = permissions.sortedBy { it.ordinal },
        deactivated = !active,
        deactivatedAt = deactivatedAt,
        createdAt = createdAt,
        lastSeenAt = lastSeenAt,
        hasPassword = passwordHash != null,
        passkeyCount = users.passkeyCount(id),
        twoFactor = twoFactor.enabled(id),
        groups = groups.groupsOf(id),
    )
}
