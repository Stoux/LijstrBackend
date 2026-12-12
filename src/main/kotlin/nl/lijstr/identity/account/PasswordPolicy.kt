package nl.lijstr.identity.account

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode

/** Min 8 characters, no other rules (VERIFY.md). BCrypt only looks at the first 72 bytes, so that's the cap. */
object PasswordPolicy {
    const val MIN_LENGTH = 8
    const val MAX_BYTES = 72

    fun check(password: String) {
        when {
            password.length < MIN_LENGTH -> throw ApiException(
                ErrorCode.WEAK_PASSWORD,
                "At least $MIN_LENGTH characters",
                "too_short",
            )

            !fitsBcrypt(password) -> throw ApiException(ErrorCode.WEAK_PASSWORD, "At most $MAX_BYTES bytes", "too_long")
        }
    }

    fun fitsBcrypt(password: String): Boolean = password.toByteArray().size <= MAX_BYTES
}
