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

    private companion object {
        // BCrypt of a random throwaway string.
        const val DUMMY_HASH = "\$2a\$10\$LJLTy7Ez6DOM0x6RNwzJMOnS8PiyBTQakD0Ws2w2SgMdtdV6nd2A."
    }
}
