package nl.lijstr.identity.twofactor

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.RECOVERY_CODE
import nl.lijstr.platform.jooq.Tables.USER_TOTP
import nl.lijstr.platform.jooq.tables.records.UserTotpRecord
import nl.lijstr.platform.security.SecretBox
import org.jooq.DSLContext
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.OffsetDateTime

/** What a login code turned out to be. */
enum class CodeKind {
    APP,
    RECOVERY,
}

/**
 * Two-step login with an authenticator app: the sealed secret, the last step used (so a code works
 * once) and the single-use recovery codes.
 */
@Service
class TwoFactor(
    private val db: DSLContext,
    private val secrets: SecretBox,
    private val passwordEncoder: PasswordEncoder,
    private val clock: Clock,
) {
    fun enabled(userId: Long): Boolean = db.fetchExists(USER_TOTP, USER_TOTP.USER_ID.eq(userId))

    fun enabledFor(ids: Collection<Long>): Set<Long> =
        if (ids.isEmpty()) {
            emptySet()
        } else {
            db
                .select(USER_TOTP.USER_ID)
                .from(USER_TOTP)
                .where(USER_TOTP.USER_ID.`in`(ids))
                .fetchSet(USER_TOTP.USER_ID)
        }

    fun recoveryLeft(userId: Long): Int =
        db.fetchCount(RECOVERY_CODE, RECOVERY_CODE.USER_ID.eq(userId), RECOVERY_CODE.USED_AT.isNull)

    /** Turns it on once [code] shows the app has [secret]; returns the recovery codes, shown once. */
    @Transactional
    fun enable(
        userId: Long,
        secret: String,
        code: String,
    ): List<String> {
        if (enabled(userId)) throw ApiException(ErrorCode.CONFLICT, "Two-step login is already on")
        val step = Totp.match(secret, code, nowStep(), 0) ?: throw ApiException(ErrorCode.TOTP_INVALID)
        db
            .insertInto(USER_TOTP)
            .set(USER_TOTP.USER_ID, userId)
            .set(USER_TOTP.SECRET, secrets.encrypt(secret, PURPOSE))
            .set(USER_TOTP.LAST_STEP, step)
            .set(USER_TOTP.ENABLED_AT, now())
            .execute()
        return newRecoveryCodes(userId)
    }

    @Transactional
    fun disable(userId: Long): Boolean {
        db.deleteFrom(RECOVERY_CODE).where(RECOVERY_CODE.USER_ID.eq(userId)).execute()
        return db.deleteFrom(USER_TOTP).where(USER_TOTP.USER_ID.eq(userId)).execute() > 0
    }

    /** Replaces every recovery code; the new ones are only ever shown now. */
    @Transactional
    fun newRecoveryCodes(userId: Long): List<String> {
        db.deleteFrom(RECOVERY_CODE).where(RECOVERY_CODE.USER_ID.eq(userId)).execute()
        val codes = List(RecoveryCodes.COUNT) { RecoveryCodes.generate() }
        codes.forEach { code ->
            db
                .insertInto(RECOVERY_CODE)
                .set(RECOVERY_CODE.USER_ID, userId)
                .set(RECOVERY_CODE.CODE_HASH, passwordEncoder.encode(RecoveryCodes.normalize(code)))
                .execute()
        }
        return codes
    }

    /** A code from the app or a recovery code, used up when it's right; null when it's neither. */
    @Transactional
    fun check(
        userId: Long,
        code: String,
    ): CodeKind? {
        val totp =
            db
                .selectFrom(USER_TOTP)
                .where(USER_TOTP.USER_ID.eq(userId))
                .forUpdate()
                .fetchOne()
        // recovery codes first: they don't need the secret, so they still work after a key change
        return when {
            totp == null -> null
            recoveryCode(userId, code) -> CodeKind.RECOVERY
            appCode(totp, code) -> CodeKind.APP
            else -> null
        }
    }

    private fun appCode(
        totp: UserTotpRecord,
        code: String,
    ): Boolean {
        val step = Totp.match(secrets.decrypt(totp.secret, PURPOSE), code, nowStep(), totp.lastStep) ?: return false
        totp.lastStep = step
        totp.store()
        return true
    }

    private fun recoveryCode(
        userId: Long,
        code: String,
    ): Boolean {
        val recovery = RecoveryCodes.normalize(code) ?: return false
        val used =
            db
                .selectFrom(RECOVERY_CODE)
                .where(RECOVERY_CODE.USER_ID.eq(userId), RECOVERY_CODE.USED_AT.isNull)
                .forUpdate()
                .fetch()
                .firstOrNull { passwordEncoder.matches(recovery, it.codeHash) }
        used?.apply { usedAt = now() }?.store()
        return used != null
    }

    private fun now() = OffsetDateTime.now(clock)

    private fun nowStep() = Totp.step(clock.instant().epochSecond)

    private companion object {
        const val PURPOSE = "totp"
    }
}

/** `abcde-fgh23`: ten characters that can't be mistaken for each other, case and dashes ignored. */
object RecoveryCodes {
    const val COUNT = 8
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
    private const val HALF = 5
    private val random = SecureRandom()

    fun generate(): String {
        val chars = (1..HALF * 2).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        return "${chars.take(HALF)}-${chars.drop(HALF)}"
    }

    /** The code as stored (lower case, no dash); null when [code] can't be one. */
    fun normalize(code: String): String? =
        code
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .takeIf { it.length == HALF * 2 && it.all { c -> c in ALPHABET } }
}
