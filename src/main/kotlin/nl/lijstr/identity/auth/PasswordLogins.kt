package nl.lijstr.identity.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.identity.twofactor.CodeKind
import nl.lijstr.identity.twofactor.TwoFactor
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.HexFormat

/**
 * The end of every password proof (the login form, a reset link, an invite for an existing
 * account): logged in, or with two-step login on, held at the code. Nobody is logged in before the
 * code is right. The held step lives [HOLD] in this session and is void once the password or the
 * two-step login changed in the meantime. A passkey login never comes here: it is both steps at once.
 */
@Component
class PasswordLogins(
    private val sessionLogin: SessionLogin,
    private val twoFactor: TwoFactor,
    private val users: UserRepository,
    private val attempts: LoginAttempts,
    private val mails: IdentityMails,
    private val clock: Clock,
) {
    fun complete(
        user: UserAccount,
        rememberMe: Boolean,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        if (!twoFactor.enabled(user.id)) {
            sessionLogin.logIn(user, rememberMe, request, response)
            return
        }
        val held = Held(user.id, rememberMe, clock.millis(), fingerprint(user))
        request.getSession(true).setAttribute(HELD_ATTRIBUTE, held.encode())
        throw ApiException(ErrorCode.TOTP_REQUIRED)
    }

    /** The second step: a code from the app or a recovery code. */
    fun finish(
        code: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): UserAccount {
        val session = request.getSession(false)
        val held = (session?.getAttribute(HELD_ATTRIBUTE) as? String)?.let(Held::decode)
        val user = held?.let { users.findById(it.userId) }?.takeIf { stillValid(held, it) }
        if (held == null || user == null) {
            session?.removeAttribute(HELD_ATTRIBUTE)
            throw ApiException(ErrorCode.LOGIN_EXPIRED)
        }
        val ip = request.remoteAddr
        attempts.checkCode(user.username, user.id, ip)
        val kind = twoFactor.check(user.id, code)
        if (kind == null) {
            attempts.record(AttemptKind.TOTP, user.username, user.id, ip, success = false, reason = "bad_code")
            throw ApiException(ErrorCode.TOTP_INVALID)
        }
        attempts.record(AttemptKind.TOTP, user.username, user.id, ip, success = true)
        session.removeAttribute(HELD_ATTRIBUTE)
        sessionLogin.logIn(user, held.rememberMe, request, response)
        if (kind == CodeKind.RECOVERY) {
            mails.securityNotice(user, SecurityChange.RECOVERY_CODE_USED, twoFactor.recoveryLeft(user.id).toString())
        }
        return user
    }

    /** Not too old, and nothing changed since the password step. */
    private fun stillValid(
        held: Held,
        user: UserAccount,
    ): Boolean =
        clock.millis() - held.at <= HOLD.toMillis() &&
            user.active &&
            held.fingerprint == fingerprint(user) &&
            twoFactor.enabled(user.id)

    /** Changes with the password, so a held step dies with a password change or reset. */
    private fun fingerprint(user: UserAccount): String =
        HexFormat
            .of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(user.passwordHash.orEmpty().toByteArray()))
            .take(FINGERPRINT_CHARS)

    /** In the session as a plain string (Spring Session JDBC serializes attributes). */
    private data class Held(
        val userId: Long,
        val rememberMe: Boolean,
        val at: Long,
        val fingerprint: String,
    ) {
        fun encode() = "$userId:$rememberMe:$at:$fingerprint"

        companion object {
            fun decode(text: String): Held? =
                text.split(':').takeIf { it.size == PARTS }?.let { (id, remember, at, print) ->
                    val userId = id.toLongOrNull()
                    val time = at.toLongOrNull()
                    if (userId == null || time == null) null else Held(userId, remember.toBoolean(), time, print)
                }
        }
    }

    private companion object {
        const val HELD_ATTRIBUTE = "lijstr.loginHeldAtCode"
        const val FINGERPRINT_CHARS = 16
        const val PARTS = 4
        val HOLD: Duration = Duration.ofMinutes(5)
    }
}
