package nl.lijstr.identity.twofactor

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.auth.AttemptKind
import nl.lijstr.identity.auth.LoginAttempts
import nl.lijstr.identity.auth.Reauth
import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration

data class TotpSetupRequest(
    /** Ignored for passkey-only accounts, which need a recent login instead. */
    val currentPassword: String? = null,
)

data class TotpSetup(
    /** For typing into the app by hand. */
    val secret: String,
    /** `otpauth://`, what the QR code holds; on a phone it opens the app. */
    val uri: String,
    /** The QR code as an SVG document. */
    val qrSvg: String,
)

data class TotpCodeRequest(
    @field:NotBlank @field:Size(max = 32) val code: String,
)

data class TotpChangeRequest(
    val currentPassword: String? = null,
    /** From the app, or a recovery code. */
    @field:NotBlank @field:Size(max = 32) val code: String,
)

data class RecoveryCodesResult(
    /** Shown once: only their hashes are kept. */
    val codes: List<String>,
)

/**
 * Turning two-step login on and off. Every change needs the password (or a recent login without one)
 * and, once it's on, a code as well: a stolen password alone can't add, remove or replace a factor.
 */
@RestController
@Tag(name = "me")
class TwoFactorController(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val reauth: Reauth,
    private val twoFactor: TwoFactor,
    private val attempts: LoginAttempts,
    private val mails: IdentityMails,
    private val clock: Clock,
) {
    @PostMapping("/me/totp/setup")
    @Operation(
        operationId = "startTotp",
        summary = "A new secret for the authenticator app; it counts once confirmed with a code",
    )
    fun setup(
        @Valid @RequestBody body: TotpSetupRequest,
        request: HttpServletRequest,
    ): TotpSetup {
        val user = me()
        if (twoFactor.enabled(user.id)) throw ApiException(ErrorCode.CONFLICT, "Two-step login is already on")
        reauth.require(user, body.currentPassword, request)
        val secret = Totp.newSecret()
        request.getSession(true).setAttribute(SETUP_ATTRIBUTE, "$secret:${clock.millis()}")
        val uri = Totp.uri(ISSUER, user.username, secret)
        return TotpSetup(secret, uri, QrSvg.of(uri))
    }

    @PostMapping("/me/totp")
    @Operation(operationId = "enableTotp", summary = "Confirm the app with its code: on, with recovery codes")
    fun enable(
        @Valid @RequestBody body: TotpCodeRequest,
        request: HttpServletRequest,
    ): RecoveryCodesResult {
        val user = me()
        val session = request.getSession(false)
        val secret = pendingSecret(session)
        attempts.checkCode(user.username, user.id, request.remoteAddr)
        val codes =
            try {
                twoFactor.enable(user.id, secret, body.code)
            } catch (e: ApiException) {
                if (e.errorCode == ErrorCode.TOTP_INVALID) failed(user, request)
                throw e
            }
        session?.removeAttribute(SETUP_ATTRIBUTE)
        mails.securityNotice(user, SecurityChange.TOTP_ON)
        return RecoveryCodesResult(codes)
    }

    @PostMapping("/me/totp/off")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "disableTotp", summary = "Turn two-step login off: password and a code")
    fun disable(
        @Valid @RequestBody body: TotpChangeRequest,
        request: HttpServletRequest,
    ) {
        val user = confirmed(body, request)
        twoFactor.disable(user.id)
        mails.securityNotice(user, SecurityChange.TOTP_OFF)
    }

    @PostMapping("/me/totp/recovery-codes")
    @Operation(operationId = "newRecoveryCodes", summary = "New recovery codes; the old ones stop working")
    fun newRecoveryCodes(
        @Valid @RequestBody body: TotpChangeRequest,
        request: HttpServletRequest,
    ): RecoveryCodesResult = RecoveryCodesResult(twoFactor.newRecoveryCodes(confirmed(body, request).id))

    /** The secret from [setup], while it's fresh; otherwise the setup starts over. */
    private fun pendingSecret(session: HttpSession?): String {
        val parts = (session?.getAttribute(SETUP_ATTRIBUTE) as? String)?.split(':')
        val at = parts?.getOrNull(1)?.toLongOrNull()
        if (parts?.size != 2 || at == null || clock.millis() - at > SETUP_TTL.toMillis()) {
            session?.removeAttribute(SETUP_ATTRIBUTE)
            throw ApiException(ErrorCode.LOGIN_EXPIRED)
        }
        return parts[0]
    }

    /** Password (or a recent login) and a valid code, which is used up. */
    private fun confirmed(
        body: TotpChangeRequest,
        request: HttpServletRequest,
    ): UserAccount {
        val user = me()
        if (!twoFactor.enabled(user.id)) throw ApiException(ErrorCode.CONFLICT, "Two-step login is off")
        reauth.require(user, body.currentPassword, request)
        attempts.checkCode(user.username, user.id, request.remoteAddr)
        if (twoFactor.check(user.id, body.code) == null) {
            failed(user, request)
            throw ApiException(ErrorCode.TOTP_INVALID)
        }
        return user
    }

    private fun failed(
        user: UserAccount,
        request: HttpServletRequest,
    ) = attempts.record(
        AttemptKind.TOTP,
        user.username,
        user.id,
        request.remoteAddr,
        success = false,
        reason = "bad_code",
    )

    private fun me(): UserAccount =
        users.findById(currentUsers.require().id) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)

    private companion object {
        const val ISSUER = "Lijstr"
        const val SETUP_ATTRIBUTE = "lijstr.totpSetup"
        val SETUP_TTL: Duration = Duration.ofMinutes(15)
    }
}
