package nl.lijstr.identity.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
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
 * expires (sliding), with a persistent cookie; without it the cookie dies with the browser.
 */
@Component
class SessionLogin(
    private val contextRepository: SecurityContextRepository,
    private val csrfTokens: CsrfTokenRepository,
    private val users: UserRepository,
    private val sessions: FindByIndexNameSessionRepository<*>,
    private val clock: Clock,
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
        rotateCsrfToken(request, response)
        users.touchLastSeen(user.id, OffsetDateTime.now(clock))
    }

    /** Makes the current session a remember-me session; also used after a passkey login. */
    fun rememberMe(request: HttpServletRequest) {
        request.getSession(true).maxInactiveInterval = REMEMBER_ME.seconds.toInt()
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
        request.getSession(false)?.invalidate()
        SecurityContextHolder.clearContext()
        csrfTokens.saveToken(null, request, response)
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
    }

    fun endAllSessions(username: String) {
        sessions.findByPrincipalName(username).keys.forEach(sessions::deleteById)
    }

    companion object {
        val REMEMBER_ME: Duration = Duration.ofDays(90)

        /** Read by the session cookie serializer to make the cookie persistent. */
        const val REMEMBER_ME_ATTRIBUTE = "nl.lijstr.identity.REMEMBER_ME"
    }
}
