package nl.lijstr.groups

import nl.lijstr.identity.twofactor.Base32
import nl.lijstr.identity.twofactor.Totp
import nl.lijstr.support.ApiClient
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InviteIntegrationTest : IntegrationTest() {
    private fun newAccount(suffix: String = "${System.nanoTime() % 1_000_000}") =
        mapOf(
            "username" to "nieuw$suffix",
            "displayName" to "Nieuwe Vriend",
            "email" to "nieuw$suffix@lijstr.test",
            "password" to "goed-wachtwoord",
        )

    private fun createInvite(
        admin: ApiClient,
        body: Map<String, Any?>,
    ): ApiClient.Response = admin.post("/api/v1/admin/invites", body).also { check(it.status == 201) { it.toString() } }

    private fun tokenOf(invite: ApiClient.Response) = invite.body["url"].asString().substringAfterLast('/')

    @Test
    fun `a new user joins through an invite and lands in the group`() {
        val admin = loggedIn(fixtures.admin())
        val (groupId, slug) = fixtures.group()
        val address = "uitgenodigd-${System.nanoTime()}@lijstr.test"
        val invite =
            createInvite(
                admin,
                mapOf(
                    "groupId" to groupId,
                    "email" to address,
                    "permissions" to listOf("movies"),
                ),
            )
        val tooMuch = admin.post("/api/v1/admin/invites", mapOf("permissions" to listOf("admin")))

        assertEquals(400, tooMuch.status)
        assertTrue(invite.body["url"].asString().startsWith("https://lijstr.test/uitnodiging/"))
        assertEquals("pending", invite.body["status"].asString())
        assertEquals(invite.body["url"].asString(), mail.linkTo(address, "/uitnodiging/"))
        assertTrue(
            mail
                .to(address)
                .last()
                .subject
                .contains("Groep $slug"),
        )

        val browser = client()
        val preview = browser.get("/api/v1/invites/${tokenOf(invite)}")
        assertEquals(slug, preview.body["group"]["slug"].asString())
        assertFalse(preview.body["forExistingUser"].asBoolean())
        assertEquals(address, preview.body["email"].asString())
        assertEquals("Ada Admin", preview.body["invitedBy"]["displayName"].asString())

        val accepted = browser.post("/api/v1/invites/${tokenOf(invite)}/accept", newAccount())

        assertEquals(200, accepted.status, accepted.toString())
        assertEquals(slug, accepted.body["groups"][0]["slug"].asString())
        assertEquals(listOf("movies"), accepted.body["permissions"].values().map { it.asString() })
        // Public by default, like the old site.
        assertTrue(accepted.body["profilePublic"].asBoolean())
        assertEquals(200, browser.get("/api/v1/me").status)
        val listed =
            admin.get("/api/v1/admin/invites").body.values().first {
                it["id"].asLong() ==
                    invite.body["id"].asLong()
            }
        assertEquals("used", listed["status"].asString())
        assertEquals(listOf("movies"), listed["permissions"].values().map { it.asString() })

        val reused = client().post("/api/v1/invites/${tokenOf(invite)}/accept", newAccount())
        assertEquals("invite_invalid", reused.errorCode())
        assertEquals("used", reused.body["reason"].asString())
    }

    @Test
    fun `an existing account accepts while logged in`() {
        val admin = loggedIn(fixtures.admin())
        val (groupId, slug) = fixtures.group()
        val user = fixtures.user()
        val invite = createInvite(admin, mapOf("groupId" to groupId, "forExistingUser" to true))

        val anonymous = client().post("/api/v1/invites/${tokenOf(invite)}/accept", newAccount())
        assertEquals("existing_only", anonymous.body["reason"].asString())

        val accepted = loggedIn(user).post("/api/v1/invites/${tokenOf(invite)}/accept-existing")

        assertEquals(200, accepted.status, accepted.toString())
        assertEquals(listOf(slug), accepted.body["groups"].values().map { it["slug"].asString() })
    }

    @Test
    fun `an active account claims an existing-account invite with its password`() {
        val admin = loggedIn(fixtures.admin())
        val (groupId, slug) = fixtures.group()
        val user = fixtures.user()
        val invite = createInvite(admin, mapOf("groupId" to groupId, "forExistingUser" to true))
        val path = "/api/v1/invites/${tokenOf(invite)}/accept-existing"

        val wrong = client().post(path, mapOf("login" to user.username, "password" to "fout-wachtwoord"))
        assertEquals("invalid_credentials", wrong.errorCode())

        val browser = client()
        val accepted = browser.post(path, mapOf("login" to user.email, "password" to user.password))

        assertEquals(200, accepted.status, accepted.toString())
        assertEquals(user.id, accepted.body["id"].asLong())
        assertEquals(listOf(slug), accepted.body["groups"].values().map { it["slug"].asString() })
        assertEquals(200, browser.get("/api/v1/me").status)
        val again = client().post(path, mapOf("login" to user.username, "password" to user.password))
        assertEquals("used", again.body["reason"].asString())
    }

    @Test
    fun `with two-step login on, an invite for an existing account still asks for the code`() {
        val admin = loggedIn(fixtures.admin())
        val (groupId, slug) = fixtures.group()
        val user = fixtures.user()
        val own = loggedIn(user)
        val secret =
            own
                .post(
                    "/api/v1/me/totp/setup",
                    mapOf("currentPassword" to user.password),
                ).body["secret"]
                .asString()
        val step = Totp.step(System.currentTimeMillis() / 1000)
        own.post("/api/v1/me/totp", mapOf("code" to Totp.code(Base32.decode(secret), step)))
        val invite = createInvite(admin, mapOf("groupId" to groupId, "forExistingUser" to true))

        val browser = client()
        val accepted =
            browser.post(
                "/api/v1/invites/${tokenOf(invite)}/accept-existing",
                mapOf("login" to user.username, "password" to user.password),
            )
        assertEquals("totp_required", accepted.errorCode())
        assertEquals(401, browser.get("/api/v1/me").status)
        // the password alone doesn't use the invite up
        assertEquals(200, browser.get("/api/v1/invites/${tokenOf(invite)}").status)
        val code = Totp.code(Base32.decode(secret), step + 1)
        assertEquals(200, browser.post("/api/v1/auth/login/code", mapOf("code" to code)).status)
        val joined = browser.post("/api/v1/invites/${tokenOf(invite)}/accept-existing", emptyMap<String, Any>())
        assertEquals(slug, joined.body["groups"][0]["slug"].asString(), joined.toString())
    }

    @Test
    fun `no invite brings a deactivated account back, only an admin does`() {
        val admin = loggedIn(fixtures.admin())
        val gone = fixtures.user(deactivated = true)
        val credentials = mapOf("login" to gone.username, "password" to gone.password)
        val plain = createInvite(admin, emptyMap())
        val theirs = createInvite(admin, mapOf("forExistingUser" to true, "email" to gone.email))

        listOf(plain, theirs).forEach {
            val refused = client().post("/api/v1/invites/${tokenOf(it)}/accept-existing", credentials)
            assertEquals("account_deactivated", refused.errorCode())
        }

        assertEquals("account_deactivated", client().login(gone.username, gone.password).errorCode())
        val active = fixtures.user()
        val forActive = mapOf("login" to active.username, "password" to active.password)
        assertEquals(200, client().post("/api/v1/invites/${tokenOf(theirs)}/accept-existing", forActive).status)
    }

    @Test
    fun `accepting while logged out needs a login for existing accounts`() {
        val invite = createInvite(loggedIn(fixtures.admin()), emptyMap())

        assertEquals(401, client().post("/api/v1/invites/${tokenOf(invite)}/accept-existing").status)
    }

    @Test
    fun `taken usernames and weak passwords are refused without using the invite`() {
        val existing = fixtures.user()
        val invite = createInvite(loggedIn(fixtures.admin()), emptyMap())
        val token = tokenOf(invite)

        val taken =
            client().post(
                "/api/v1/invites/$token/accept",
                newAccount() + ("username" to existing.username.uppercase()),
            )
        assertEquals("username_taken", taken.errorCode())
        val emailTaken = client().post("/api/v1/invites/$token/accept", newAccount() + ("email" to existing.email))
        assertEquals("email_taken", emailTaken.errorCode())
        val weak = client().post("/api/v1/invites/$token/accept", newAccount() + ("password" to "kort"))
        assertEquals("weak_password", weak.errorCode())
        val badName = client().post("/api/v1/invites/$token/accept", newAccount() + ("username" to "met spatie"))
        assertEquals("validation_failed", badName.errorCode())

        assertEquals(200, client().post("/api/v1/invites/$token/accept", newAccount()).status)
    }

    @Test
    fun `revoked, expired and unknown links each say why`() {
        val admin = loggedIn(fixtures.admin())
        val revoked = createInvite(admin, emptyMap())
        admin.post("/api/v1/admin/invites/${revoked.body["id"].asLong()}/revoke")
        val expired = createInvite(admin, emptyMap())
        db.execute("update invite set expires_at = now() - interval '1 day' where id = ${expired.body["id"].asLong()}")

        assertEquals("revoked", client().get("/api/v1/invites/${tokenOf(revoked)}").body["reason"].asString())
        assertEquals("expired", client().get("/api/v1/invites/${tokenOf(expired)}").body["reason"].asString())
        assertEquals("unknown", client().get("/api/v1/invites/nope").body["reason"].asString())

        // Resend gives an expired link another 14 days; a revoked one stays dead.
        val resent = admin.post("/api/v1/admin/invites/${expired.body["id"].asLong()}/resend")
        assertEquals("pending", resent.body["status"].asString())
        assertEquals(
            "revoked",
            admin.post("/api/v1/admin/invites/${revoked.body["id"].asLong()}/resend").body["reason"].asString(),
        )
    }

    @Test
    fun `resend mails the link again`() {
        val admin = loggedIn(fixtures.admin())
        val address = "opnieuw-${System.nanoTime()}@lijstr.test"
        val invite = createInvite(admin, mapOf("email" to address))

        admin.post("/api/v1/admin/invites/${invite.body["id"].asLong()}/resend")

        assertEquals(2, mail.to(address).size)
        assertNull(invite.body["group"]?.takeIf { !it.isNull })
    }

    @Test
    fun `guessing invite tokens gets rate limited per IP`() {
        val guesser = client(ip = "10.3.0.1")
        repeat(10) { guesser.post("/api/v1/invites/guess-$it/accept", newAccount()) }

        assertEquals("rate_limited", guesser.post("/api/v1/invites/guess-x/accept", newAccount()).errorCode())
    }

    @Test
    fun `only admins manage invites`() {
        val member = loggedIn(fixtures.user())

        assertEquals("forbidden", member.get("/api/v1/admin/invites").errorCode())
        assertEquals("forbidden", member.post("/api/v1/admin/invites", emptyMap<String, Any>()).errorCode())
    }
}
