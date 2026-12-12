package nl.lijstr.identity.account

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Me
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
)

data class ChangePasswordRequest(
    /** Ignored for passkey-only accounts, which have no password yet. */
    val currentPassword: String? = null,
    @field:NotBlank val newPassword: String,
)

@RestController
@Tag(name = "me")
class MeController(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val meService: MeService,
    private val passwordEncoder: PasswordEncoder,
    private val sessionLogin: SessionLogin,
    private val mails: IdentityMails,
) {
    @GetMapping("/me")
    @Operation(operationId = "getMe", summary = "The logged-in user")
    fun me(): Me = meService.me(currentUsers.require().id)

    @PatchMapping("/me")
    @Transactional
    @Operation(operationId = "updateMe", summary = "Change your own profile")
    fun update(
        @Valid @RequestBody body: UpdateMeRequest,
    ): Me {
        val user = users.findById(currentUsers.require().id) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        val email = body.email?.trim()?.takeIf { !it.equals(user.email, ignoreCase = true) }
        if (email != null && users.emailTaken(email, exceptUserId = user.id)) throw ApiException(ErrorCode.EMAIL_TAKEN)
        users.updateProfile(user.id, body.displayName?.trim(), email, body.uiLang, body.profilePublic)
        if (email != null) mails.securityNotice(user, SecurityChange.EMAIL_CHANGED, email, to = user.email)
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
        val hash = user.passwordHash
        if (hash != null) {
            val current = body.currentPassword.orEmpty()
            if (!PasswordPolicy.fitsBcrypt(current) || !passwordEncoder.matches(current, hash)) {
                throw ApiException(ErrorCode.INVALID_CREDENTIALS)
            }
        }
        PasswordPolicy.check(body.newPassword)
        users.updatePasswordHash(user.id, passwordEncoder.encode(body.newPassword)!!)
        sessionLogin.endOtherSessions(user.username, request)
        mails.securityNotice(user, SecurityChange.PASSWORD_CHANGED)
    }
}
