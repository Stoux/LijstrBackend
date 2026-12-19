package nl.lijstr.identity.account

import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.EMAIL_CHANGE
import nl.lijstr.platform.security.Tokens
import nl.lijstr.platform.web.RateLimit
import org.jooq.DSLContext
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * A new e-mail address only counts once its confirm link is used, so a typo can't send password
 * resets to someone else. Until then the old address stays. Only the token's SHA-256 is stored.
 */
@Service
class EmailChanges(
    private val db: DSLContext,
    private val users: UserRepository,
    private val mails: IdentityMails,
    private val clock: Clock,
) {
    private val requests = RateLimit(MAX_REQUESTS, Duration.ofHours(1))

    /** The address waiting for confirmation, if any. */
    fun pending(userId: Long): String? =
        db
            .select(EMAIL_CHANGE.NEW_EMAIL)
            .from(EMAIL_CHANGE)
            .where(EMAIL_CHANGE.USER_ID.eq(userId), EMAIL_CHANGE.EXPIRES_AT.gt(OffsetDateTime.now(clock)))
            .fetchOne { it.value1().toString() }

    @Transactional
    fun request(
        user: UserAccount,
        email: String,
    ) {
        val key = user.id.toString()
        if (requests.exceeded(key)) throw ApiException(ErrorCode.RATE_LIMITED)
        requireFree(email, user.id)
        requests.hit(key)
        val token = Tokens.random()
        val now = OffsetDateTime.now(clock)
        cancel(user.id)
        db
            .insertInto(EMAIL_CHANGE)
            .set(EMAIL_CHANGE.USER_ID, user.id)
            .set(EMAIL_CHANGE.NEW_EMAIL, email)
            .set(EMAIL_CHANGE.TOKEN_HASH, Tokens.sha256(token))
            .set(EMAIL_CHANGE.CREATED_AT, now)
            .set(EMAIL_CHANGE.EXPIRES_AT, now.plus(VALIDITY))
            .execute()
        mails.confirmEmail(user, email, token)
    }

    fun cancel(userId: Long) {
        db.deleteFrom(EMAIL_CHANGE).where(EMAIL_CHANGE.USER_ID.eq(userId)).execute()
    }

    /** Moves the account to the new address and tells the old one. Returns the new address. */
    @Transactional
    fun confirm(token: String): String {
        val change =
            db
                .selectFrom(EMAIL_CHANGE)
                .where(
                    EMAIL_CHANGE.TOKEN_HASH.eq(Tokens.sha256(token)),
                    EMAIL_CHANGE.EXPIRES_AT.gt(OffsetDateTime.now(clock)),
                ).forUpdate()
                .fetchOne() ?: throw ApiException(ErrorCode.TOKEN_INVALID)
        val user = users.findById(change.userId)?.takeIf { it.active } ?: throw ApiException(ErrorCode.TOKEN_INVALID)
        val email = change.newEmail.toString()
        // Someone else may have taken it since the request.
        requireFree(email, user.id)
        users.updateProfile(user.id, null, email, null, null)
        cancel(user.id)
        mails.securityNotice(user, SecurityChange.EMAIL_CHANGED, email, to = user.email)
        return email
    }

    private fun requireFree(
        email: String,
        userId: Long,
    ) {
        if (users.emailTaken(email, exceptUserId = userId)) throw ApiException(ErrorCode.EMAIL_TAKEN)
    }

    @Scheduled(cron = "0 29 3 * * *", zone = "Europe/Amsterdam")
    fun purgeExpired() {
        db.deleteFrom(EMAIL_CHANGE).where(EMAIL_CHANGE.EXPIRES_AT.lt(OffsetDateTime.now(clock))).execute()
    }

    private companion object {
        val VALIDITY: Duration = Duration.ofHours(24)
        const val MAX_REQUESTS = 5
    }
}
