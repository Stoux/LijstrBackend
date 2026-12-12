package nl.lijstr.identity

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeIntegrationTest : IntegrationTest() {
    @Test
    fun `me needs a login`() {
        val response = client().get("/api/v1/me")

        assertEquals(401, response.status)
        assertEquals("unauthenticated", response.errorCode())
    }

    @Test
    fun `profile changes, and an e-mail change notifies the old address`() {
        val user = fixtures.user()
        val client = loggedIn(user)
        val newEmail = "nieuw-${System.nanoTime()}@lijstr.test"

        val response =
            client.patch(
                "/api/v1/me",
                mapOf("displayName" to "Nieuwe Naam", "email" to newEmail, "uiLang" to "en", "profilePublic" to true),
            )

        assertEquals(200, response.status, response.toString())
        assertEquals("Nieuwe Naam", response.body["displayName"].asString())
        assertEquals(newEmail, response.body["email"].asString())
        assertEquals("en", response.body["uiLang"].asString())
        assertTrue(response.body["profilePublic"].asBoolean())
        assertEquals("security_email_changed", mail.to(user.email).last().tag)
    }

    @Test
    fun `an e-mail address in use by someone else is refused`() {
        val other = fixtures.user()
        val client = loggedIn(fixtures.user())

        val response = client.patch("/api/v1/me", mapOf("email" to other.email.uppercase()))

        assertEquals(409, response.status)
        assertEquals("email_taken", response.errorCode())
    }

    @Test
    fun `invalid profile values are validation errors`() {
        val client = loggedIn(fixtures.user())

        val response = client.patch("/api/v1/me", mapOf("uiLang" to "de", "email" to "geen-adres"))

        assertEquals("validation_failed", response.errorCode())
        assertEquals(
            setOf("uiLang", "email"),
            response.body["fieldErrors"]
                .values()
                .map { it["field"].asString() }
                .toSet(),
        )
    }

    @Test
    fun `password change checks the current one, logs out elsewhere and mails`() {
        val user = fixtures.user()
        val elsewhere = loggedIn(user)
        val client = loggedIn(user)

        assertEquals(
            "invalid_credentials",
            client
                .post(
                    "/api/v1/me/password",
                    mapOf("currentPassword" to "fout", "newPassword" to "lang-genoeg"),
                ).errorCode(),
        )
        assertEquals(
            "weak_password",
            client
                .post(
                    "/api/v1/me/password",
                    mapOf("currentPassword" to user.password, "newPassword" to "kort"),
                ).errorCode(),
        )
        val changed =
            client.post(
                "/api/v1/me/password",
                mapOf(
                    "currentPassword" to user.password,
                    "newPassword" to "lang-genoeg",
                ),
            )

        assertEquals(204, changed.status, changed.toString())
        assertEquals(200, client.get("/api/v1/me").status)
        assertEquals(401, elsewhere.get("/api/v1/me").status)
        assertEquals("security_password_changed", mail.to(user.email).last().tag)
    }
}
