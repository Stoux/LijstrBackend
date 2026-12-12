package nl.lijstr.identity.auth

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.account.UserRepository
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Sessions of deactivated (or vanished) accounts end on their next request, so deactivating
 * someone logs them out everywhere. Also keeps `last_seen_at` roughly current.
 * Not a bean: Boot would also register it as a plain servlet filter.
 */
class ActiveUserFilter(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val clock: Clock,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val authentication = SecurityContextHolder.getContext().authentication
        if (authentication != null && authentication.isAuthenticated &&
            authentication !is AnonymousAuthenticationToken
        ) {
            val user = currentUsers.current()
            if (user == null) {
                request.getSession(false)?.invalidate()
                SecurityContextHolder.clearContext()
            } else {
                val now = OffsetDateTime.now(clock)
                if (user.lastSeenAt == null || user.lastSeenAt.isBefore(now.minus(LAST_SEEN_RESOLUTION))) {
                    users.touchLastSeen(user.id, now)
                }
            }
        }
        filterChain.doFilter(request, response)
    }

    private companion object {
        val LAST_SEEN_RESOLUTION: Duration = Duration.ofMinutes(10)
    }
}
