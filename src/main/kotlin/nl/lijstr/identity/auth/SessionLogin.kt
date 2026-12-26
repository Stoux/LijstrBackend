package nl.lijstr.identity.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.SessionsEnded
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CsrfTokenRepository
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Web sessions (Spring Session JDBC). The principal name is the username, which is also what
 * Spring Session indexes sessions by. Remember-me = 90 days of inactivity before the session
 * expires (sliding), with a persistent cookie that slides along ([RememberMeRenewal]); without
 * it the cookie dies with the browser.
 */
@Component
class SessionLogin(
    private val contextRepository: SecurityContextRepository,
    private val csrfTokens: CsrfTokenRepository,
    private val users: UserRepository,
    private val sessions: FindByIndexNameSessionRepository<*>,
    private val clock: Clock,
    private val events: ApplicationEventPublisher,
) {
    fun logIn(
        user: UserAccount,
        rememberMe: Boolean,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        // New session id on login, against session fixation.
        if (request.getSession(false) != null) request.changeSessionId()
        val authentication = UsernamePasswordAuthenticationToken.authenticated(user.username, null, emptyList())
        val context = SecurityContextHolder.createEmptyContext().apply { this.authentication = authentication }
        SecurityContextHolder.setContext(context)
        contextRepository.saveContext(context, request, response)
        if (rememberMe) rememberMe(request)
        markAuthenticated(request)
        rotateCsrfToken(request, response)
        users.touchLastSeen(user.id, OffsetDateTime.now(clock))
    }

    /** Notes that the user just proved who they are (password or passkey), for re-auth checks. */
    fun markAuthenticated(request: HttpServletRequest) {
        val session = request.getSession(true)
        session.setAttribute(AUTHENTICATED_AT_ATTRIBUTE, clock.millis())
        // For the sessions list in Settings: which browser this is.
        request.getHeader("User-Agent")?.take(DEVICE_MAX)?.let { session.setAttribute(DEVICE_ATTRIBUTE, it) }
    }

    /** Whether this session logged in within [FRESH_LOGIN]; a remembered session from last month isn't. */
    fun recentlyAuthenticated(request: HttpServletRequest): Boolean {
        val at = request.getSession(false)?.getAttribute(AUTHENTICATED_AT_ATTRIBUTE) as? Long ?: return false
        return clock.millis() - at <= FRESH_LOGIN.toMillis()
    }

    /** Makes the current session a remember-me session; also used after a passkey login. */
    fun rememberMe(request: HttpServletRequest) {
        val session = request.getSession(true)
        session.maxInactiveInterval = REMEMBER_ME.seconds.toInt()
        session.setAttribute(RememberMeRenewal.COOKIE_WRITTEN_AT, clock.millis())
        request.setAttribute(REMEMBER_ME_ATTRIBUTE, true)
    }

    fun rotateCsrfToken(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        csrfTokens.saveToken(csrfTokens.generateToken(request), request, response)
    }

    fun logOut(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val username = SecurityContextHolder.getContext().authentication?.name
        request.getSession(false)?.invalidate()
        SecurityContextHolder.clearContext()
        csrfTokens.saveToken(null, request, response)
        username?.let(::ended)
    }

    /** After a password change: everywhere else is logged out, this browser stays in. */
    fun endOtherSessions(
        username: String,
        request: HttpServletRequest,
    ) {
        val current = request.getSession(false)?.id
        sessions
            .findByPrincipalName(username)
            .keys
            .filter { it != current }
            .forEach(sessions::deleteById)
        ended(username)
    }

    fun endAllSessions(username: String) {
        sessions.findByPrincipalName(username).keys.forEach(sessions::deleteById)
        ended(username)
    }

    /** Ends one of [username]'s sessions (Settings › Account). */
    fun endSession(
        username: String,
        sessionId: String,
    ) {
        sessions.deleteById(sessionId)
        ended(username)
    }

    /** Live streams of ended sessions close right away instead of at the next sweep. */
    private fun ended(username: String) {
        users.findByUsername(username)?.let { events.publishEvent(SessionsEnded(it.id)) }
    }

    companion object {
        val REMEMBER_ME: Duration = Duration.ofDays(90)
        val FRESH_LOGIN: Duration = Duration.ofMinutes(10)
        const val AUTHENTICATED_AT_ATTRIBUTE = "nl.lijstr.identity.AUTHENTICATED_AT"
        const val DEVICE_ATTRIBUTE = "nl.lijstr.identity.DEVICE"
        private const val DEVICE_MAX = 300

        /** Read by the session cookie serializer to make the cookie persistent. */
        const val REMEMBER_ME_ATTRIBUTE = "nl.lijstr.identity.REMEMBER_ME"
    }
}
