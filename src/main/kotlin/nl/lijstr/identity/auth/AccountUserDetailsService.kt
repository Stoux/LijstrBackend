package nl.lijstr.identity.auth

import nl.lijstr.identity.account.UserRepository
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service

/**
 * Only used by the passkey login, which needs a UserDetailsService. Authorities stay empty:
 * permissions are read fresh per request by CurrentUsers.
 */
@Service
class AccountUserDetailsService(
    private val users: UserRepository,
) : UserDetailsService {
    override fun loadUserByUsername(username: String): UserDetails {
        val user = users.findByUsername(username) ?: throw UsernameNotFoundException("Unknown user")
        return User
            .withUsername(user.username)
            .password(user.passwordHash ?: "")
            .disabled(!user.active)
            .authorities(emptyList())
            .build()
    }
}
