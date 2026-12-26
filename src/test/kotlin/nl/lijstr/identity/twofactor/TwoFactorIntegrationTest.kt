package nl.lijstr.identity.twofactor

import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.AUDIT_LOG
import nl.lijstr.platform.jooq.Tables.PASSKEY
import nl.lijstr.platform.jooq.Tables.USER_TOTP
import nl.lijstr.support.ApiClient
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TwoFactorIntegrationTest : IntegrationTest() {
    /** The app's code [ahead] steps from now (one step either way counts), so tests don't wait for the next one. */
    private fun code(
        secret: String,
        ahead: Long = 0,
    ) = Totp.code(Base32.decode(secret), Totp.step(System.currentTimeMillis() / 1000) + ahead)

    /** Turns it on for [user] with a code for this step; returns the secret and the recovery codes. */
    private fun turnOn(
        user: Fixtures.User,
        api: ApiClient = loggedIn(user),
    ): Pair<String, List<String>> {
        val setup = api.post("/api/v1/me/totp/setup", mapOf("currentPassword" to user.password))
        assertEquals(200, setup.status, setup.toString())
        val secret = setup.body["secret"].asString()
        val on = api.post("/api/v1/me/totp", mapOf("code" to code(secret)))
        assertEquals(200, on.status, on.toString())
        return secret to on.body["codes"].values().map { it.asString() }
    }

    private fun held(user: Fixtures.User): ApiClient =
        client().also { assertEquals("totp_required", it.login(user.username, user.password).errorCode()) }

    @Test
    fun `turning it on needs the password and a code from the app, then every password login asks for one`() {
        val user = fixtures.user()
        val api = loggedIn(user)
        assertEquals(
            "invalid_credentials",
            api.post("/api/v1/me/totp/setup", mapOf("currentPassword" to "fout")).errorCode(),
        )
        val setup = api.post("/api/v1/me/totp/setup", mapOf("currentPassword" to user.password)).body
        val secret = setup["secret"].asString()
        assertTrue(setup["uri"].asString().startsWith("otpauth://totp/Lijstr:${user.username}?secret=$secret"))
        assertTrue(setup["qrSvg"].asString().startsWith("<svg"))
        assertEquals("totp_invalid", api.post("/api/v1/me/totp", mapOf("code" to "000000")).errorCode())
        val codes =
            api
                .post(
                    "/api/v1/me/totp",
                    mapOf("code" to code(secret)),
                ).body["codes"]
                .values()
                .map { it.asString() }
        assertEquals(8, codes.size)
        assertTrue(codes.all { it.matches(Regex("[a-z2-9]{5}-[a-z2-9]{5}")) })
        assertTrue(mail.to(user.email).any { it.tag == "security_totp_on" })
        val me = api.get("/api/v1/me").body
        assertEquals(true to 8, me["twoFactor"].asBoolean() to me["recoveryCodesLeft"].asInt())

        // The password alone logs nobody in.
        val browser = held(user)
        assertEquals(401, browser.get("/api/v1/me").status)
        assertEquals("totp_invalid", browser.post("/api/v1/auth/login/code", mapOf("code" to "123456")).errorCode())
        val next = code(secret, ahead = 1)
        val done = browser.post("/api/v1/auth/login/code", mapOf("code" to next))
        assertEquals(200, done.status, done.toString())
        assertEquals(user.id, browser.get("/api/v1/me").body["id"].asLong())

        // A code works once.
        assertEquals("totp_invalid", held(user).post("/api/v1/auth/login/code", mapOf("code" to next)).errorCode())
    }

    @Test
    fun `a recovery code works once and says so by mail, and turning it off needs password and code`() {
        val user = fixtures.user()
        val (_, codes) = turnOn(user)
        val browser = held(user)
        assertEquals(200, browser.post("/api/v1/auth/login/code", mapOf("code" to codes[0].uppercase())).status)
        assertTrue(mail.to(user.email).any { it.tag == "security_recovery_code_used" })
        assertEquals(7, browser.get("/api/v1/me").body["recoveryCodesLeft"].asInt())
        assertEquals("totp_invalid", held(user).post("/api/v1/auth/login/code", mapOf("code" to codes[0])).errorCode())

        val wrong = browser.post("/api/v1/me/totp/off", mapOf("currentPassword" to "fout", "code" to codes[1]))
        assertEquals("invalid_credentials", wrong.errorCode())
        val noCode = browser.post("/api/v1/me/totp/off", mapOf("currentPassword" to user.password, "code" to "000000"))
        assertEquals("totp_invalid", noCode.errorCode())
        assertEquals(
            204,
            browser.post("/api/v1/me/totp/off", mapOf("currentPassword" to user.password, "code" to codes[1])).status,
        )
        assertTrue(mail.to(user.email).any { it.tag == "security_totp_off" })
        assertEquals(200, client().login(user.username, user.password).status)
    }

    @Test
    fun `a recovery code still gets in when the app secret can't be opened, after a key change`() {
        val user = fixtures.user()
        val (_, codes) = turnOn(user)
        db
            .update(USER_TOTP)
            .set(USER_TOTP.SECRET, Random.nextBytes(48))
            .where(USER_TOTP.USER_ID.eq(user.id))
            .execute()
        val browser = held(user)
        assertEquals(200, browser.post("/api/v1/auth/login/code", mapOf("code" to codes[0])).status)
        assertEquals(user.id, browser.get("/api/v1/me").body["id"].asLong())
    }

    @Test
    fun `new recovery codes replace the old ones`() {
        val user = fixtures.user()
        val (_, codes) = turnOn(user)
        val browser = held(user)
        browser.post("/api/v1/auth/login/code", mapOf("code" to codes[0]))
        val fresh =
            browser
                .post("/api/v1/me/totp/recovery-codes", mapOf("currentPassword" to user.password, "code" to codes[1]))
                .body["codes"]
                .values()
                .map { it.asString() }
        assertEquals(8, fresh.size)
        assertEquals("totp_invalid", held(user).post("/api/v1/auth/login/code", mapOf("code" to codes[2])).errorCode())
        assertEquals(200, held(user).post("/api/v1/auth/login/code", mapOf("code" to fresh[0])).status)
    }

    @Test
    fun `the held step dies with a password change, and without one there's nothing to finish`() {
        val user = fixtures.user()
        val (secret, _) = turnOn(user)
        assertEquals("login_expired", client().post("/api/v1/auth/login/code", mapOf("code" to "123456")).errorCode())
        val browser = held(user)
        db
            .update(APP_USER)
            .set(APP_USER.PASSWORD_HASH, "{noop}changed")
            .where(APP_USER.ID.eq(user.id))
            .execute()
        val late = browser.post("/api/v1/auth/login/code", mapOf("code" to code(secret, ahead = 1)))
        assertEquals("login_expired", late.errorCode())
    }

    @Test
    fun `five wrong codes and it stops trying`() {
        val user = fixtures.user()
        turnOn(user)
        val browser = held(user)
        repeat(5) {
            assertEquals("totp_invalid", browser.post("/api/v1/auth/login/code", mapOf("code" to "000000")).errorCode())
        }
        assertEquals("rate_limited", browser.post("/api/v1/auth/login/code", mapOf("code" to "000000")).errorCode())
    }

    @Test
    fun `a reset link is only the password step`() {
        val user = fixtures.user()
        val (_, codes) = turnOn(user)
        client().post("/api/v1/auth/password-reset", mapOf("email" to user.email))
        val resetMail = mail.awaitTagged(user.email, "password_reset", 1).single()
        val token = Regex("""/nieuw-wachtwoord/(\S+)""").find(resetMail.text)!!.groupValues[1]
        val browser = client()
        val reset =
            browser.post(
                "/api/v1/auth/password-reset/confirm",
                mapOf("token" to token, "newPassword" to "een-nieuw-wachtwoord"),
            )
        assertEquals("totp_required", reset.errorCode())
        assertEquals(401, browser.get("/api/v1/me").status)
        assertEquals(200, browser.post("/api/v1/auth/login/code", mapOf("code" to codes[0])).status)
    }

    @Test
    fun `an admin turns it off for a lost phone, logged and mailed`() {
        val admin = fixtures.user(permissions = setOf(Permission.ADMIN))
        val user = fixtures.user()
        turnOn(user)
        val reset = loggedIn(admin).post("/api/v1/admin/users/${user.id}/totp/reset")
        assertEquals(200, reset.status, reset.toString())
        assertFalse(reset.body["twoFactor"].asBoolean())
        assertTrue(mail.to(user.email).any { it.tag == "security_totp_reset" })
        assertTrue(
            db.fetchExists(
                AUDIT_LOG,
                AUDIT_LOG.ACTION.eq("user.totp_reset").and(AUDIT_LOG.TARGET_ID.eq(user.id)),
            ),
        )
        assertEquals(200, client().login(user.username, user.password).status)
        assertEquals(403, loggedIn(user).post("/api/v1/admin/users/${admin.id}/totp/reset").status)
    }

    @Test
    fun `removing your password needs a passkey and the password, then only the passkey gets in`() {
        val user = fixtures.user()
        val api = loggedIn(user)
        val noPasskey = api.post("/api/v1/me/password/remove", mapOf("currentPassword" to user.password))
        assertEquals("passkey_required", noPasskey.errorCode())
        db
            .insertInto(PASSKEY)
            .set(PASSKEY.USER_ID, user.id)
            .set(PASSKEY.CREDENTIAL_ID, Random.nextBytes(16))
            .set(PASSKEY.PUBLIC_KEY, Random.nextBytes(32))
            .set(PASSKEY.NAME, "Telefoon")
            .execute()
        assertEquals(
            "invalid_credentials",
            api.post("/api/v1/me/password/remove", mapOf("currentPassword" to "fout")).errorCode(),
        )
        assertEquals(204, api.post("/api/v1/me/password/remove", mapOf("currentPassword" to user.password)).status)
        assertFalse(api.get("/api/v1/me").body["hasPassword"].asBoolean())
        assertTrue(mail.to(user.email).any { it.tag == "security_password_removed" })
        assertEquals("invalid_credentials", client().login(user.username, user.password).errorCode())
    }
}
