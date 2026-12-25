package nl.lijstr.identity.account

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Me
import nl.lijstr.identity.auth.PasswordCheck
import nl.lijstr.identity.auth.Reauth
import nl.lijstr.identity.auth.SessionLogin
import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class UpdateMeRequest(
    @field:Size(min = 1, max = 50) val displayName: String? = null,
    @field:Email @field:Size(max = 254) val email: String? = null,
    @field:Pattern(regexp = "nl|en") val uiLang: String? = null,
    val profilePublic: Boolean? = null,
    @field:Schema(
        description =
            "Needed to change the e-mail of an account with a password; passkey-only accounts " +
                "need a login of the last 10 minutes instead (else 403 reauth_required)",
    )
    val currentPassword: String? = null,
    @field:Schema(description = "Up to 3 letters or digits; empty = back to the automatic ones")
    @field:Pattern(regexp = "^[\\p{L}\\p{N}]{0,3}$")
    val initials: String? = null,
    @field:Schema(description = "Avatar colour `#rrggbb`; empty = back to the default")
    @field:Pattern(regexp = "^(#[0-9a-fA-F]{6})?$")
    val color: String? = null,
)

data class ChangePasswordRequest(
    /** Ignored for passkey-only accounts, which have no password yet. */
    val currentPassword: String? = null,
    @field:NotBlank val newPassword: String,
)

data class RemovePasswordRequest(
    @field:NotBlank val currentPassword: String,
)

@RestController
@Tag(name = "me")
class MeController(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val look: AccountLook,
    private val meService: MeService,
    private val passwordEncoder: PasswordEncoder,
    private val passwordCheck: PasswordCheck,
    private val sessionLogin: SessionLogin,
    private val mails: IdentityMails,
    private val emailChanges: EmailChanges,
    private val reauth: Reauth,
) {
    @GetMapping("/me")
    @Operation(operationId = "getMe", summary = "The logged-in user")
    fun me(): Me = meService.me(currentUsers.require().id)

    @PostMapping("/me/onboarding/done")
    @Operation(operationId = "finishOnboarding", summary = "Through Welkom: it doesn't come back")
    fun finishOnboarding(): Me {
        val userId = currentUsers.require().id
        look.finishOnboarding(userId)
        return meService.me(userId)
    }

    @PatchMapping("/me")
    @Transactional
    @Operation(
        operationId = "updateMe",
        summary = "Change your own profile; a new e-mail address waits in `pendingEmail` for its confirm link",
    )
    fun update(
        @Valid @RequestBody body: UpdateMeRequest,
        request: HttpServletRequest,
    ): Me {
        val user = users.findById(currentUsers.require().id) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        val email = body.email?.trim()?.takeIf { !it.equals(user.email, ignoreCase = true) }
        if (email != null) {
            reauth.require(user, body.currentPassword, request)
            emailChanges.request(user, email)
        }
        users.updateProfile(user.id, body.displayName?.trim(), null, body.uiLang, body.profilePublic)
        look.update(user.id, body.initials?.trim(), body.color?.trim())
        return meService.me(user.id)
    }

    @PostMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "changePassword", summary = "Change (or first set) your password; logs out other sessions")
    fun changePassword(
        @Valid @RequestBody body: ChangePasswordRequest,
        request: HttpServletRequest,
    ) {
        val user = users.findById(currentUsers.require().id) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        passwordCheck.verifyCurrent(user, body.currentPassword, request.remoteAddr)
        PasswordPolicy.check(body.newPassword)
        users.updatePasswordHash(user.id, passwordEncoder.encode(body.newPassword)!!)
        sessionLogin.endOtherSessions(user.username, request)
        mails.securityNotice(user, SecurityChange.PASSWORD_CHANGED)
    }

    @PostMapping("/me/password/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
        operationId = "removePassword",
        summary = "Log in with your passkeys only from now on; logs out other sessions",
    )
    fun removePassword(
        @Valid @RequestBody body: RemovePasswordRequest,
        request: HttpServletRequest,
    ) {
        val user = users.findById(currentUsers.require().id) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        if (user.passwordHash == null) return
        if (users.passkeyCount(user.id) == 0) throw ApiException(ErrorCode.PASSKEY_REQUIRED)
        passwordCheck.verifyCurrent(user, body.currentPassword, request.remoteAddr)
        users.clearPasswordHash(user.id)
        sessionLogin.endOtherSessions(user.username, request)
        mails.securityNotice(user, SecurityChange.PASSWORD_REMOVED)
    }
}
