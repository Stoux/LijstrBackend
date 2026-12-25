package nl.lijstr.identity.auth

import nl.lijstr.platform.db.eqCitext
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.LOGIN_ATTEMPT
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

enum class AttemptKind(
    val code: String,
) {
    LOGIN("login"),
    PASSWORD_RESET("password_reset"),
    INVITE_ACCEPT("invite_accept"),

    /** A code from the app or a recovery code, after the password. */
    TOTP("totp"),
}

/**
 * Rate limits from `login_attempt` (VERIFY.md): login 5 fails / 15 min per account (counted since
 * the last success) and 20 / 15 min per IP; reset 3 requests / hour per e-mail; invite accept
 * 10 fails / 15 min per IP. Rows are kept 30 days.
 */
@Component
class LoginAttempts(
    private val db: DSLContext,
    private val clock: Clock,
) {
    fun checkLogin(
        login: String,
        userId: Long?,
        ip: String,
    ) {
        if (loginLocked(login, userId, ip)) {
            record(AttemptKind.LOGIN, login, userId, ip, success = false, reason = RATE_LIMITED)
            throw ApiException(ErrorCode.RATE_LIMITED)
        }
    }

    /** The login limits without throwing, for the passkey handlers that write their own answer. */
    fun loginLocked(
        login: String?,
        userId: Long?,
        ip: String,
    ): Boolean {
        val since = now().minus(WINDOW)
        val ipLocked = countFailures(AttemptKind.LOGIN, LOGIN_ATTEMPT.IP.eq(ip), since) >= IP_LIMIT
        return ipLocked || (login != null && accountLocked(login, userId, since))
    }

    private fun accountLocked(
        login: String,
        userId: Long?,
        since: OffsetDateTime,
        kind: AttemptKind = AttemptKind.LOGIN,
    ): Boolean {
        val account = accountCondition(login, userId)
        val lastSuccess =
            db
                .select(DSL.max(LOGIN_ATTEMPT.AT))
                .from(LOGIN_ATTEMPT)
                .where(kind(kind), account, LOGIN_ATTEMPT.SUCCESS.isTrue)
                .fetchOne(0, OffsetDateTime::class.java)
        val accountFrom = listOfNotNull(since, lastSuccess).max()
        return countFailures(kind, account, accountFrom) >= ACCOUNT_LIMIT
    }

    /** Codes after the password: the same 5 per account and 20 per IP in 15 minutes as passwords. */
    fun checkCode(
        username: String,
        userId: Long,
        ip: String,
    ) {
        val since = now().minus(WINDOW)
        val ipLocked = countFailures(AttemptKind.TOTP, LOGIN_ATTEMPT.IP.eq(ip), since) >= IP_LIMIT
        if (ipLocked || accountLocked(username, userId, since, AttemptKind.TOTP)) {
            record(AttemptKind.TOTP, username, userId, ip, success = false, reason = RATE_LIMITED)
            throw ApiException(ErrorCode.RATE_LIMITED)
        }
    }

    fun checkPasswordReset(
        email: String,
        ip: String,
    ) {
        val requests =
            db.fetchCount(
                LOGIN_ATTEMPT,
                kind(AttemptKind.PASSWORD_RESET),
                LOGIN_ATTEMPT.USERNAME.eqCitext(email),
                LOGIN_ATTEMPT.AT.gt(now().minus(RESET_WINDOW)),
                LOGIN_ATTEMPT.REASON.isDistinctFrom(RATE_LIMITED),
            )
        if (requests >= RESET_LIMIT) {
            record(AttemptKind.PASSWORD_RESET, email, null, ip, success = false, reason = RATE_LIMITED)
            throw ApiException(ErrorCode.RATE_LIMITED)
        }
    }

    fun checkInviteAccept(ip: String) {
        if (countFailures(AttemptKind.INVITE_ACCEPT, LOGIN_ATTEMPT.IP.eq(ip), now().minus(WINDOW)) >= INVITE_LIMIT) {
            throw ApiException(ErrorCode.RATE_LIMITED)
        }
    }

    fun record(
        kind: AttemptKind,
        username: String?,
        userId: Long?,
        ip: String,
        success: Boolean,
        reason: String? = null,
    ) {
        db
            .insertInto(LOGIN_ATTEMPT)
            .set(LOGIN_ATTEMPT.KIND, kind.code)
            .set(LOGIN_ATTEMPT.USERNAME, username)
            .set(LOGIN_ATTEMPT.USER_ID, userId)
            .set(LOGIN_ATTEMPT.IP, ip)
            .set(LOGIN_ATTEMPT.SUCCESS, success)
            .set(LOGIN_ATTEMPT.REASON, reason)
            .set(LOGIN_ATTEMPT.AT, now())
            .execute()
    }

    @Scheduled(cron = "0 23 3 * * *", zone = "Europe/Amsterdam")
    fun purgeOld(): Int = db.deleteFrom(LOGIN_ATTEMPT).where(LOGIN_ATTEMPT.AT.lt(now().minus(RETENTION))).execute()

    private fun countFailures(
        kind: AttemptKind,
        who: Condition,
        since: OffsetDateTime,
    ): Int =
        db.fetchCount(
            LOGIN_ATTEMPT,
            kind(kind),
            who,
            LOGIN_ATTEMPT.SUCCESS.isFalse,
            LOGIN_ATTEMPT.REASON.isDistinctFrom(RATE_LIMITED),
            LOGIN_ATTEMPT.AT.gt(since),
        )

    private fun accountCondition(
        login: String,
        userId: Long?,
    ): Condition =
        LOGIN_ATTEMPT.USERNAME.eqCitext(login).let { byName ->
            userId?.let { byName.or(LOGIN_ATTEMPT.USER_ID.eq(it)) }
                ?: byName
        }

    private fun kind(kind: AttemptKind) = LOGIN_ATTEMPT.KIND.eq(kind.code)

    private fun now() = OffsetDateTime.now(clock)

    companion object {
        const val RATE_LIMITED = "rate_limited"
        const val ACCOUNT_LIMIT = 5
        const val IP_LIMIT = 20
        const val RESET_LIMIT = 3
        const val INVITE_LIMIT = 10
        val WINDOW: Duration = Duration.ofMinutes(15)
        val RESET_WINDOW: Duration = Duration.ofHours(1)
        val RETENTION: Duration = Duration.ofDays(30)
    }
}
