package nl.lijstr.identity

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.account.MeService
import nl.lijstr.identity.account.NewAccount
import nl.lijstr.identity.account.PasswordPolicy
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.auth.AttemptKind
import nl.lijstr.identity.auth.LoginAttempts
import nl.lijstr.identity.auth.PasswordCheck
import nl.lijstr.identity.auth.PasswordLogins
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Bean Validation pattern for new usernames: 2-32 of letters, digits, `.`, `_`, `-`. */
const val USERNAME_PATTERN = "^[A-Za-z0-9._-]{2,32}$"

data class AccountRequest(
    val username: String,
    val displayName: String,
    val email: String,
    /** Null = passkey-only (admin-created accounts). */
    val password: String?,
    val uiLang: String = "nl",
    /** Granted right away, on behalf of [grantedBy] (the inviter). */
    val permissions: Set<Permission> = emptySet(),
    val grantedBy: Long? = null,
)

data class VerifiedAccount(
    val id: Long,
    val active: Boolean,
)

/** Account creation and login for other modules (invites). */
@Service
class Accounts(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val passwordLogins: PasswordLogins,
    private val meService: MeService,
    private val attempts: LoginAttempts,
    private val passwordCheck: PasswordCheck,
) {
    @Transactional
    fun create(request: AccountRequest): Long {
        request.password?.let(PasswordPolicy::check)
        if (users.usernameTaken(request.username)) throw ApiException(ErrorCode.USERNAME_TAKEN)
        if (users.emailTaken(request.email)) throw ApiException(ErrorCode.EMAIL_TAKEN)
        val id =
            users.insert(
                NewAccount(
                    username = request.username.trim(),
                    displayName = request.displayName.trim(),
                    email = request.email.trim(),
                    passwordHash = request.password?.let(passwordEncoder::encode),
                    uiLang = request.uiLang,
                ),
            )
        if (request.permissions.isNotEmpty()) users.replacePermissions(id, request.permissions, request.grantedBy)
        return id
    }

    /** Starts a session for [userId] (no remember-me), or asks for their code first; returns their [Me]. */
    fun logIn(
        userId: Long,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        val user = users.findById(userId) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        passwordLogins.complete(user, rememberMe = false, request, response)
        return meService.me(userId)
    }

    fun me(userId: Long): Me = meService.me(userId)

    /**
     * Checks a password login (rate limited, recorded) without refusing deactivated accounts; the
     * caller decides.
     */
    fun verifyPassword(
        login: String,
        password: String,
        ip: String,
    ): VerifiedAccount = passwordCheck.verify(login, password, ip).let { VerifiedAccount(it.id, it.active) }

    /** Rate limit for accepting invites, counted per IP over failed (invalid) attempts. */
    fun guardInviteAccept(ip: String) = attempts.checkInviteAccept(ip)

    fun recordInviteAccept(
        ip: String,
        userId: Long?,
        success: Boolean,
        reason: String? = null,
    ) = attempts.record(AttemptKind.INVITE_ACCEPT, null, userId, ip, success, reason)
}
