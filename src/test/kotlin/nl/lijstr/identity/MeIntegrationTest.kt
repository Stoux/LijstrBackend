package nl.lijstr.identity

import nl.lijstr.identity.auth.SessionLogin
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeIntegrationTest : IntegrationTest() {
    @Test
    fun `initials and avatar colour are yours to set and to reset`() {
        val api = loggedIn(fixtures.user())

        val set = api.patch("/api/v1/me", mapOf("initials" to "wj", "color" to "#AABBCC"))
        val bad = api.patch("/api/v1/me", mapOf("color" to "rood"))
        val reset = api.patch("/api/v1/me", mapOf("initials" to "", "color" to ""))

        assertEquals("WJ", set.body["initials"].asString())
        assertEquals("#aabbcc", set.body["color"].asString())
        assertEquals("validation_failed", bad.errorCode())
        assertTrue(reset.body["color"].isNull)
        assertTrue(reset.body["initials"].asString() != "WJ")
    }

    @Test
    fun `your sessions are listed and one can be logged out from another`() {
        val user = fixtures.user()
        val here = loggedIn(user)
        val there = loggedIn(user)

        val list =
            here
                .get("/api/v1/me/sessions")
                .body
                .values()
                .toList()
        val other = list.first { !it["current"].asBoolean() }["id"].asString()
        val ended = here.delete("/api/v1/me/sessions/$other")

        assertEquals(2, list.size)
        assertTrue(list[0]["current"].asBoolean())
        assertTrue(list.none { it["id"].asString().length > 16 })
        assertEquals(204, ended.status)
        assertEquals(401, there.get("/api/v1/me").status)
        assertEquals(200, here.get("/api/v1/me").status)
        assertEquals(404, here.delete("/api/v1/me/sessions/$other").status)
    }

    @Test
    fun `welkom shows once for new and existing accounts, until it's done`() {
        val admin = loggedIn(fixtures.admin())
        val existing = loggedIn(fixtures.user())
        val made =
            admin.post(
                "/api/v1/admin/users",
                mapOf(
                    "username" to "nieuwkomer",
                    "displayName" to "Nieuw Komer",
                    "email" to "nieuwkomer@lijstr.test",
                    "password" to "een-lang-wachtwoord",
                ),
            )
        val newcomer = client().apply { login("nieuwkomer", "een-lang-wachtwoord") }

        val before = newcomer.get("/api/v1/me").body
        val done = newcomer.post("/api/v1/me/onboarding/done", null)

        assertEquals(201, made.status, "$made")
        assertEquals("new", before["onboarding"].asString())
        assertTrue(before["memberSince"].isString)
        assertEquals("existing", existing.get("/api/v1/me").body["onboarding"].asString())
        assertEquals("done", done.body["onboarding"].asString())
        assertEquals("done", newcomer.get("/api/v1/me").body["onboarding"].asString())
    }

    @Test
    fun `me needs a login`() {
        val response = client().get("/api/v1/me")

        assertEquals(401, response.status)
        assertEquals("unauthenticated", response.errorCode())
    }

    @Test
    fun `profile changes, a new e-mail address counts after its link and tells the old one`() {
        val user = fixtures.user()
        val client = loggedIn(user)
        val newEmail = "nieuw-${System.nanoTime()}@lijstr.test"

        val response =
            client.patch(
                "/api/v1/me",
                mapOf(
                    "displayName" to "Nieuwe Naam",
                    "email" to newEmail,
                    "uiLang" to "en",
                    "profilePublic" to true,
                    "currentPassword" to user.password,
                ),
            )

        assertEquals(200, response.status, response.toString())
        assertEquals("Nieuwe Naam", response.body["displayName"].asString())
        assertEquals("en", response.body["uiLang"].asString())
        assertTrue(response.body["profilePublic"].asBoolean())
        // Nothing moves until the link in the new mailbox is used.
        assertEquals(user.email, response.body["email"].asString())
        assertEquals(newEmail, response.body["pendingEmail"].asString())
        assertTrue(mail.to(user.email).isEmpty())

        val token = mail.linkTo(newEmail, "/email-bevestigen/").substringAfterLast('/')
        val confirmed = client().post("/api/v1/auth/email-change/confirm", mapOf("token" to token))
        val again = client().post("/api/v1/auth/email-change/confirm", mapOf("token" to token))

        assertEquals(newEmail, confirmed.body["email"].asString(), confirmed.toString())
        val me = client.get("/api/v1/me").body
        assertEquals(newEmail, me["email"].asString())
        assertTrue(me["pendingEmail"].isNull)
        assertEquals("security_email_changed", mail.to(user.email).last().tag)
        assertEquals("token_invalid", again.errorCode())
    }

    @Test
    fun `a pending e-mail address can be replaced or cancelled, and dies after a day`() {
        val user = fixtures.user()
        val client = loggedIn(user)
        val typo = "typfout-${System.nanoTime()}@lijstr.test"
        val right = "goed-${System.nanoTime()}@lijstr.test"

        fun ask(email: String) = client.patch("/api/v1/me", mapOf("email" to email, "currentPassword" to user.password))

        fun confirm(email: String) =
            client().post(
                "/api/v1/auth/email-change/confirm",
                mapOf("token" to mail.linkTo(email, "/email-bevestigen/").substringAfterLast('/')),
            )

        ask(typo)
        ask(right)
        assertEquals("token_invalid", confirm(typo).errorCode())
        val cancelled = client.delete("/api/v1/me/email-change")
        assertTrue(cancelled.body["pendingEmail"].isNull)
        assertEquals("token_invalid", confirm(right).errorCode())

        ask(right)
        db.execute("update email_change set expires_at = now() - interval '1 minute' where user_id = ${user.id}")
        assertTrue(client.get("/api/v1/me").body["pendingEmail"].isNull)
        assertEquals("token_invalid", confirm(right).errorCode())

        // Someone else took the address in the meantime.
        ask(right)
        val other = fixtures.user()
        db.execute("update app_user set email = '$right' where id = ${other.id}")
        assertEquals("email_taken", confirm(right).errorCode())
        assertEquals(user.email, client.get("/api/v1/me").body["email"].asString())

        ask("nog-een-$right")
        assertEquals("rate_limited", ask("en-nog-een-$right").errorCode())
    }

    @Test
    fun `an e-mail change needs the current password, or a fresh login without one`() {
        val user = fixtures.user()
        val client = loggedIn(user)
        val newEmail = "nieuw-${System.nanoTime()}@lijstr.test"

        val missing = client.patch("/api/v1/me", mapOf("email" to newEmail))
        val wrong = client.patch("/api/v1/me", mapOf("email" to newEmail, "currentPassword" to "fout"))
        val nameOnly = client.patch("/api/v1/me", mapOf("displayName" to "Mag Zonder"))
        db.execute("update app_user set password_hash = null where id = ${user.id}")
        val fresh = client.patch("/api/v1/me", mapOf("email" to newEmail))
        // A login long ago: the session no longer knows when it authenticated.
        db.execute(
            "delete from spring_session_attributes a using spring_session s " +
                "where a.session_primary_id = s.primary_id and s.principal_name = '${user.username}' " +
                "and a.attribute_name = '${SessionLogin.AUTHENTICATED_AT_ATTRIBUTE}'",
        )
        val stale = client.patch("/api/v1/me", mapOf("email" to "ander-$newEmail"))

        assertEquals("invalid_credentials", missing.errorCode())
        assertEquals("invalid_credentials", wrong.errorCode())
        assertEquals(200, nameOnly.status)
        assertEquals(200, fresh.status, fresh.toString())
        assertEquals(403, stale.status)
        assertEquals("reauth_required", stale.errorCode())
    }

    @Test
    fun `current password guesses share the login lockout`() {
        val user = fixtures.user()
        val client = client(ip = "10.4.0.1").also { it.login(user.username, user.password) }

        repeat(5) {
            client.post(
                "/api/v1/me/password",
                mapOf(
                    "currentPassword" to "fout-$it",
                    "newPassword" to "nieuw-genoeg",
                ),
            )
        }
        val locked =
            client.post(
                "/api/v1/me/password",
                mapOf(
                    "currentPassword" to user.password,
                    "newPassword" to "nieuw-genoeg",
                ),
            )

        assertEquals("rate_limited", locked.errorCode())
        assertEquals("rate_limited", client().login(user.username, user.password).errorCode())
    }

    @Test
    fun `an e-mail address in use by someone else is refused`() {
        val other = fixtures.user()
        val user = fixtures.user()
        val client = loggedIn(user)

        val response =
            client.patch(
                "/api/v1/me",
                mapOf(
                    "email" to other.email.uppercase(),
                    "currentPassword" to user.password,
                ),
            )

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
