package nl.lijstr.identity

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PasswordResetIntegrationTest : IntegrationTest() {
    @Test
    fun `reset by mail logs you in, the link works once and old sessions end`() {
        val user = fixtures.user()
        val oldSession = loggedIn(user)

        val request = client().post("/api/v1/auth/password-reset", mapOf("email" to user.email))

        assertEquals(202, request.status)
        val link = mail.linkTo(user.email, "/nieuw-wachtwoord/")
        assertTrue(link.startsWith("https://lijstr.test/nieuw-wachtwoord/"))
        val token = link.substringAfterLast('/')

        val browser = client()
        val confirmed =
            browser.post(
                "/api/v1/auth/password-reset/confirm",
                mapOf(
                    "token" to token,
                    "newPassword" to "nieuw-wachtwoord",
                ),
            )

        assertEquals(200, confirmed.status, confirmed.toString())
        assertEquals(user.id, confirmed.body["id"].asLong())
        assertEquals(200, browser.get("/api/v1/me").status)
        assertEquals(401, oldSession.get("/api/v1/me").status)
        assertEquals(200, client().login(user.username, "nieuw-wachtwoord").status)
        assertEquals("invalid_credentials", client().login(user.username, user.password).errorCode())
        assertTrue(mail.to(user.email).any { it.tag == "security_password_changed" })

        val again =
            client().post(
                "/api/v1/auth/password-reset/confirm",
                mapOf(
                    "token" to token,
                    "newPassword" to "nog-een-keer",
                ),
            )
        assertEquals("token_invalid", again.errorCode())
    }

    @Test
    fun `unknown addresses get the same 202 and no mail`() {
        val address = "nobody-${System.nanoTime()}@lijstr.test"

        assertEquals(202, client().post("/api/v1/auth/password-reset", mapOf("email" to address)).status)
        assertTrue(mail.to(address).isEmpty())
    }

    @Test
    fun `expired tokens and weak passwords are refused`() {
        val user = fixtures.user()
        client().post("/api/v1/auth/password-reset", mapOf("email" to user.email))
        val token = mail.linkTo(user.email, "/nieuw-wachtwoord/").substringAfterLast('/')

        val weak =
            client().post(
                "/api/v1/auth/password-reset/confirm",
                mapOf("token" to token, "newPassword" to "kort"),
            )
        assertEquals("weak_password", weak.errorCode())
        assertEquals("too_short", weak.body["reason"].asString())

        db.execute("update password_reset set expires_at = now() - interval '1 minute' where user_id = ${user.id}")
        val expired =
            client().post(
                "/api/v1/auth/password-reset/confirm",
                mapOf(
                    "token" to token,
                    "newPassword" to "lang-genoeg",
                ),
            )
        assertEquals("token_invalid", expired.errorCode())
    }

    @Test
    fun `three requests per hour per address`() {
        val user = fixtures.user()
        repeat(
            3,
        ) { assertEquals(202, client().post("/api/v1/auth/password-reset", mapOf("email" to user.email)).status) }

        val fourth = client().post("/api/v1/auth/password-reset", mapOf("email" to user.email))

        assertEquals(429, fourth.status)
        assertEquals("rate_limited", fourth.errorCode())
        // The mails go out in the background: wait for the three, not just the first.
        assertEquals(3, mail.awaitTagged(user.email, "password_reset", 3).size)
    }

    @Test
    fun `the mail follows the user's language`() {
        val user = fixtures.user()
        db.execute("update app_user set ui_lang = 'en' where id = ${user.id}")

        client().post("/api/v1/auth/password-reset", mapOf("email" to user.email))

        assertEquals("Set a new password", mail.last(user.email).subject)
    }
}
