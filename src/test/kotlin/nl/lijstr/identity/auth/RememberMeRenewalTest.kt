package nl.lijstr.identity.auth

import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.session.web.http.DefaultCookieSerializer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RememberMeRenewalTest {
    private val now = Instant.parse("2026-12-23T12:00:00Z")
    private val filter =
        RememberMeRenewal(
            DefaultCookieSerializer().apply { setCookieName("LIJSTR_SESSION") },
            Clock.fixed(now, ZoneOffset.UTC),
        )

    /** The Set-Cookie a request on a session like this gets, if any. */
    private fun visit(
        interval: Duration,
        writtenAgo: Duration?,
    ): Pair<String?, MockHttpSession> {
        val session = MockHttpSession().apply { maxInactiveInterval = interval.seconds.toInt() }
        writtenAgo?.let { session.setAttribute(RememberMeRenewal.COOKIE_WRITTEN_AT, now.minus(it).toEpochMilli()) }
        val response = MockHttpServletResponse()
        filter.doFilter(MockHttpServletRequest().apply { setSession(session) }, response, MockFilterChain())
        return response.getHeader("Set-Cookie") to session
    }

    @Test
    fun `a remembered session gets its 90 days again once a day`() {
        val (cookie, session) = visit(SessionLogin.REMEMBER_ME, writtenAgo = Duration.ofHours(25))
        assertTrue(cookie!!.contains("Max-Age=${SessionLogin.REMEMBER_ME.seconds}"), cookie)
        assertEquals(now.toEpochMilli(), session.getAttribute(RememberMeRenewal.COOKIE_WRITTEN_AT))

        assertTrue(visit(SessionLogin.REMEMBER_ME, writtenAgo = null).first!!.contains("Max-Age="))
    }

    @Test
    fun `not again within the day, and never for a browser-only session`() {
        assertNull(visit(SessionLogin.REMEMBER_ME, writtenAgo = Duration.ofHours(2)).first)
        assertNull(visit(Duration.ofHours(24), writtenAgo = null).first)
    }
}
