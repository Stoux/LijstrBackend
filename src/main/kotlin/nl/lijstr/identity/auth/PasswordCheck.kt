package nl.lijstr.identity.auth

import nl.lijstr.identity.account.PasswordPolicy
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component

/**
 * Username-or-e-mail + password, rate limited and recorded in `login_attempt`. Says nothing about
 * deactivation: the password login refuses those, the existing-account invite reactivates them.
 */
@Component
class PasswordCheck(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val attempts: LoginAttempts,
) {
    /**
     * The rate limit is checked first, so during a lockout even the right password gets
     * `rate_limited`: answering differently would tell a guesser they hit it.
     */
    fun verify(
        rawLogin: String,
        password: String,
        ip: String,
    ): UserAccount {
        val login = rawLogin.trim()
        val user = users.findByLogin(login)
        attempts.checkLogin(login, user?.id, ip)
        val hash = user?.passwordHash
        // Always run BCrypt, so an unknown login takes as long as a wrong password.
        val matches = PasswordPolicy.fitsBcrypt(password) && passwordEncoder.matches(password, hash ?: DUMMY_HASH)
        if (user == null || hash == null || !matches) {
            attempts.record(AttemptKind.LOGIN, login, user?.id, ip, success = false, reason = "bad_credentials")
            throw ApiException(ErrorCode.INVALID_CREDENTIALS)
        }
        return user
    }

    /**
     * The current password of a logged-in [user] (changing the password or e-mail). Wrong guesses
     * count in the same per-account bucket as logins, so a stolen session can't brute-force it.
     */
    fun verifyCurrent(
        user: UserAccount,
        password: String?,
        ip: String,
    ) {
        val hash = user.passwordHash ?: return
        attempts.checkLogin(user.username, user.id, ip)
        val current = password.orEmpty()
        if (!PasswordPolicy.fitsBcrypt(current) || !passwordEncoder.matches(current, hash)) {
            attempts.record(
                AttemptKind.LOGIN,
                user.username,
                user.id,
                ip,
                success = false,
                reason = "bad_current_password",
            )
            throw ApiException(ErrorCode.INVALID_CREDENTIALS)
        }
    }

    private companion object {
        // BCrypt of a random throwaway string.
        const val DUMMY_HASH = "\$2a\$10\$LJLTy7Ez6DOM0x6RNwzJMOnS8PiyBTQakD0Ws2w2SgMdtdV6nd2A."
    }
}
