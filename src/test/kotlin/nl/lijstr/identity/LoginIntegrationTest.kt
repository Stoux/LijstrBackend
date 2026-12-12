package nl.lijstr.identity

import nl.lijstr.identity.auth.LoginAttempts
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.jooq.impl.DSL
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoginIntegrationTest : IntegrationTest() {
    @Test
    fun `an imported BCrypt hash logs in and lands in the legacy group with its permissions`() {
        val user = fixtures.user(displayName = "Robin Oud", permissions = setOf(Permission.MOVIES))
        val (groupId, slug) = fixtures.group(members = arrayOf(user))
        val client = client()

        val response = client.login(user.username, Fixtures.IMPORTED_PASSWORD)

        assertEquals(200, response.status, response.toString())
        assertEquals(user.id, response.body["id"].asLong())
        assertEquals(listOf("movies"), response.body["permissions"].values().map { it.asString() })
        assertEquals(slug, response.body["groups"][0]["slug"].asString())
        assertEquals(groupId, response.body["groups"][0]["id"].asLong())
        assertEquals("R", response.body["initials"].asString())
        assertTrue(response.body["hasPassword"].asBoolean())
        assertEquals(200, client.get("/api/v1/me").status)
    }

    @Test
    fun `login works with the e-mail address in any case`() {
        val user = fixtures.user()

        assertEquals(200, client().login(user.email.uppercase(), user.password).status)
    }

    @Test
    fun `wrong passwords and unknown logins get the same answer`() {
        val user = fixtures.user()

        assertEquals("invalid_credentials", client().login(user.username, "nope-nope").errorCode())
        assertEquals("invalid_credentials", client().login("nobody-${System.nanoTime()}", "nope-nope").errorCode())
    }

    @Test
    fun `deactivated accounts can't log in`() {
        val user = fixtures.user(deactivated = true)

        val response = client().login(user.username, user.password)

        assertEquals(400, response.status)
        assertEquals("account_deactivated", response.errorCode())
    }

    @Test
    fun `remember-me makes the cookie persistent and the session last 90 days`() {
        val user = fixtures.user()

        val remembered = client().login(user.username, user.password, rememberMe = true)
        val browserOnly = client().login(user.username, user.password, rememberMe = false)

        assertTrue(remembered.setCookie("LIJSTR_SESSION")!!.contains("Max-Age="))
        assertFalse(browserOnly.setCookie("LIJSTR_SESSION")!!.contains("Max-Age="))
        val intervals =
            db
                .resultQuery("select max_inactive_interval from spring_session where principal_name = ?", user.username)
                .fetch(0, Int::class.java)
                .toSet()
        assertEquals(setOf(90 * 24 * 3600, 24 * 3600), intervals)
    }

    @Test
    fun `logins need the CSRF token`() {
        val user = fixtures.user()
        val client = client()

        val response =
            client.post(
                "/api/v1/auth/login",
                mapOf("login" to user.username, "password" to user.password),
                csrf = false,
            )

        assertEquals(403, response.status)
        assertEquals("forbidden", response.errorCode())
    }

    @Test
    fun `the CSRF token rotates on login and still works after`() {
        val user = fixtures.user()
        val client = client()
        val before = client.cookies["XSRF-TOKEN"]

        client.login(user.username, user.password)

        assertNotNull(client.cookies["XSRF-TOKEN"])
        assertTrue(before != client.cookies["XSRF-TOKEN"])
        assertEquals(200, client.patch("/api/v1/me", mapOf("uiLang" to "en")).status)
    }

    @Test
    fun `logout ends the session`() {
        val client = loggedIn(fixtures.user())

        assertEquals(204, client.post("/api/v1/auth/logout").status)

        val me = client.get("/api/v1/me")
        assertEquals(401, me.status)
        assertEquals("unauthenticated", me.errorCode())
    }

    @Test
    fun `five failures lock the account for a while, even for the right password`() {
        val user = fixtures.user()
        val client = client(ip = "10.1.0.1")
        repeat(5) { assertEquals("invalid_credentials", client.login(user.username, "wrong-password").errorCode()) }

        val response = client.login(user.username, user.password)

        assertEquals(429, response.status)
        assertEquals("rate_limited", response.errorCode())
        // Other accounts from another IP are unaffected.
        val other = fixtures.user()
        assertEquals(200, client(ip = "10.1.0.2").login(other.username, other.password).status)
    }

    @Test
    fun `twenty failures from one IP block that IP`() {
        val client = client(ip = "10.2.0.1")
        repeat(20) { client.login("nobody-$it-${System.nanoTime()}", "wrong-password") }
        val user = fixtures.user()

        assertEquals("rate_limited", client.login(user.username, user.password).errorCode())
        assertEquals(200, client(ip = "10.2.0.2").login(user.username, user.password).status)
    }

    @Test
    fun `old login attempts are purged`(
        @Autowired attempts: LoginAttempts,
    ) {
        db.execute(
            "insert into login_attempt (kind, username, ip, success, at) " +
                "values ('login', 'old', '1.1.1.1', false, now() - interval '31 days')",
        )

        attempts.purgeOld()

        assertEquals(0, db.fetchCount(DSL.table("login_attempt"), DSL.field("username").eq("old")))
    }

    @Test
    fun `deactivating someone ends their sessions`() {
        val admin = fixtures.admin()
        val user = fixtures.user()
        val userClient = loggedIn(user)

        val response = loggedIn(admin).patch("/api/v1/admin/users/${user.id}", mapOf("deactivated" to true))

        assertEquals(200, response.status, response.toString())
        assertTrue(response.body["deactivated"].asBoolean())
        assertEquals(401, userClient.get("/api/v1/me").status)
        assertNull(db.resultQuery("select 1 from spring_session where principal_name = ?", user.username).fetchAny())
    }
}
