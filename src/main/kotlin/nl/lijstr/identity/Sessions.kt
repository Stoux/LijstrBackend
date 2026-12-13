package nl.lijstr.identity

import nl.lijstr.identity.account.UserRepository
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.stereotype.Service

/** One or more of [userId]'s login sessions ended (logout, password change, deactivation, Settings). */
data class SessionsEnded(
    val userId: Long,
)

/** Which login sessions still count, for things that outlive a request (live streams). */
@Service
class LiveSessions(
    private val sessions: FindByIndexNameSessionRepository<*>,
    private val users: UserRepository,
) {
    /** [userId]'s unexpired session ids; none once the account is deactivated. */
    fun alive(userId: Long): Set<String> {
        val user = users.findById(userId)?.takeIf { it.active } ?: return emptySet()
        return sessions
            .findByPrincipalName(user.username)
            .filterValues { !it.isExpired }
            .keys
    }
}
