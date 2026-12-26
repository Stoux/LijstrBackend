package nl.lijstr.identity.auth

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.session.web.http.CookieSerializer
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock
import java.time.Duration

/**
 * A remember-me cookie only gets written when its session starts, so it would run out 90 days
 * after login however often someone comes back. This writes it again, at most once a day, so the
 * 90 days count from the last visit, like the session itself.
 * Not a bean: Boot would also register it as a plain servlet filter.
 */
class RememberMeRenewal(
    private val cookies: CookieSerializer,
    private val clock: Clock,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val session = request.getSession(false)
        if (session != null && session.maxInactiveInterval >= SessionLogin.REMEMBER_ME.seconds) {
            val now = clock.millis()
            val written = session.getAttribute(COOKIE_WRITTEN_AT) as? Long
            if (written == null || now - written >= RENEW_AFTER.toMillis()) {
                val cookie = CookieSerializer.CookieValue(request, response, session.id)
                cookie.cookieMaxAge = SessionLogin.REMEMBER_ME.seconds.toInt()
                cookies.writeCookieValue(cookie)
                session.setAttribute(COOKIE_WRITTEN_AT, now)
            }
        }
        filterChain.doFilter(request, response)
    }

    companion object {
        val RENEW_AFTER: Duration = Duration.ofDays(1)
        const val COOKIE_WRITTEN_AT = "nl.lijstr.identity.REMEMBER_ME_WRITTEN_AT"
    }
}
