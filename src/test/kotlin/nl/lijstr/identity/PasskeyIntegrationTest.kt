package nl.lijstr.identity

import com.webauthn4j.data.AttestationConveyancePreference
import com.webauthn4j.data.AuthenticatorAttachment
import com.webauthn4j.data.AuthenticatorSelectionCriteria
import com.webauthn4j.data.PublicKeyCredentialCreationOptions
import com.webauthn4j.data.PublicKeyCredentialParameters
import com.webauthn4j.data.PublicKeyCredentialRequestOptions
import com.webauthn4j.data.PublicKeyCredentialRpEntity
import com.webauthn4j.data.PublicKeyCredentialType
import com.webauthn4j.data.PublicKeyCredentialUserEntity
import com.webauthn4j.data.ResidentKeyRequirement
import com.webauthn4j.data.UserVerificationRequirement
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier
import com.webauthn4j.data.client.Origin
import com.webauthn4j.data.client.challenge.DefaultChallenge
import com.webauthn4j.test.authenticator.webauthn.PackedAuthenticator
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor
import com.webauthn4j.test.client.ClientPlatform
import nl.lijstr.support.ApiClient
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Full WebAuthn ceremonies against a virtual authenticator, from the origin in lijstr.public-url. */
class PasskeyIntegrationTest : IntegrationTest() {
    private val platform =
        ClientPlatform(Origin("https://lijstr.test"), WebAuthnAuthenticatorAdaptor(PackedAuthenticator()))

    @Test
    fun `register a passkey, then log in with it`() {
        val user = fixtures.user()
        val client = loggedIn(user)

        val registered = register(client, "Testsleutel")

        assertEquals(200, registered.status, registered.toString())
        assertEquals("security_passkey_added", mail.to(user.email).last().tag)
        val passkeys = client.get("/api/v1/me/passkeys").body
        assertEquals(listOf("Testsleutel"), passkeys.values().map { it["name"].asString() })

        val browser = client()
        val login = passkeyLogin(browser, rememberMe = true)

        assertEquals(200, login.status, login.toString())
        assertEquals(user.id, login.body["id"].asLong())
        assertEquals(1, login.body["passkeyCount"].asInt())
        assertTrue(login.setCookie("LIJSTR_SESSION")!!.contains("Max-Age=7776000"))
        val xsrf = login.raw.getCookie("XSRF-TOKEN")!!
        assertEquals("Lax", xsrf.getAttribute("SameSite"))
        assertTrue(xsrf.secure)
        assertEquals(200, browser.get("/api/v1/me").status)
        assertTrue(browser.get("/api/v1/me/passkeys").body[0]["lastUsedAt"].isString)
    }

    @Test
    fun `registering needs a login`() {
        val response = client().post("/api/v1/auth/webauthn/register/options")

        assertEquals(401, response.status)
    }

    @Test
    fun `a removed passkey doesn't log in`() {
        val user = fixtures.user()
        register(loggedIn(user), "Weg")
        db.execute("delete from passkey where user_id = ${user.id}")
        val browser = client()

        val response = passkeyLogin(browser)

        assertEquals(400, response.status)
        assertEquals("invalid_credentials", response.errorCode())
    }

    @Test
    fun `a locked account stays locked for passkeys, and passkey failures count per IP`() {
        val user = fixtures.user()
        register(loggedIn(user), "Sleutel")
        repeat(5) { client(ip = "10.5.0.1").login(user.username, "fout-$it") }

        val locked = passkeyLogin(client(ip = "10.5.0.2"))

        assertEquals("rate_limited", locked.errorCode())
        db.execute("delete from passkey where user_id = ${user.id}")
        val guesser = client(ip = "10.5.0.3")
        repeat(20) { passkeyLogin(guesser) }
        assertEquals("rate_limited", passkeyLogin(guesser).errorCode())
    }

    @Test
    fun `rename and remove, but never the last way in`() {
        val user = fixtures.user()
        val client = loggedIn(user)
        register(client, "Oude naam")
        val id = client.get("/api/v1/me/passkeys").body[0]["id"].asLong()

        val renamed = client.patch("/api/v1/me/passkeys/$id", mapOf("name" to "Nieuwe naam"))
        assertEquals("Nieuwe naam", renamed.body["name"].asString())

        // Passkey-only account: the passkey is the only way in.
        db.execute("update app_user set password_hash = null where id = ${user.id}")
        val passkeyOnly = client()
        passkeyLogin(passkeyOnly)
        val refused = passkeyOnly.delete("/api/v1/me/passkeys/$id")
        assertEquals("last_login_method", refused.body["reason"].asString())

        // A first password needs no current one.
        assertEquals(204, passkeyOnly.post("/api/v1/me/password", mapOf("newPassword" to "eerste-wachtwoord")).status)
        assertEquals(204, passkeyOnly.delete("/api/v1/me/passkeys/$id").status)
        assertEquals(0, passkeyOnly.get("/api/v1/me/passkeys").body.size())
        assertEquals(404, passkeyOnly.delete("/api/v1/me/passkeys/$id").status)
        // Setting the password logged out the other session.
        assertEquals(401, client.get("/api/v1/me").status)
    }

    private fun register(
        client: ApiClient,
        label: String,
    ): ApiClient.Response {
        val options = client.post("/api/v1/auth/webauthn/register/options").body
        val creation =
            PublicKeyCredentialCreationOptions(
                PublicKeyCredentialRpEntity(options["rp"]["id"].asString(), options["rp"]["name"].asString()),
                PublicKeyCredentialUserEntity(
                    decode(options["user"]["id"]),
                    options["user"]["name"].asString(),
                    options["user"]["displayName"].asString(),
                ),
                DefaultChallenge(decode(options["challenge"])),
                listOf(
                    PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256),
                ),
                options["timeout"].asLong(),
                emptyList(),
                AuthenticatorSelectionCriteria(
                    AuthenticatorAttachment.PLATFORM,
                    ResidentKeyRequirement.REQUIRED,
                    UserVerificationRequirement.PREFERRED,
                ),
                AttestationConveyancePreference.NONE,
                null,
            )
        val credential = platform.create(creation)
        val response = checkNotNull(credential.response)
        return client.post(
            "/api/v1/auth/webauthn/register",
            mapOf(
                "publicKey" to
                    mapOf(
                        "credential" to
                            mapOf(
                                "id" to encode(credential.rawId),
                                "rawId" to encode(credential.rawId),
                                "response" to
                                    mapOf(
                                        "attestationObject" to encode(response.attestationObject),
                                        "clientDataJSON" to encode(response.clientDataJSON),
                                        "transports" to listOf("internal"),
                                    ),
                                "type" to "public-key",
                                "clientExtensionResults" to emptyMap<String, Any>(),
                                "authenticatorAttachment" to "platform",
                            ),
                        "label" to label,
                    ),
            ),
        )
    }

    private fun passkeyLogin(
        browser: ApiClient,
        rememberMe: Boolean = false,
    ): ApiClient.Response {
        val options = browser.post("/api/v1/auth/webauthn/authenticate/options").body
        val request =
            PublicKeyCredentialRequestOptions(
                DefaultChallenge(decode(options["challenge"])),
                options["timeout"].asLong(),
                options["rpId"].asString(),
                null,
                UserVerificationRequirement.PREFERRED,
                null,
            )
        val assertion = platform.get(request)
        val response = checkNotNull(assertion.response)
        return browser.post(
            "/api/v1/auth/webauthn/login?rememberMe=$rememberMe",
            mapOf(
                "id" to encode(assertion.rawId),
                "rawId" to encode(assertion.rawId),
                "response" to
                    mapOf(
                        "authenticatorData" to encode(response.authenticatorData),
                        "clientDataJSON" to encode(response.clientDataJSON),
                        "signature" to encode(response.signature),
                        "userHandle" to response.userHandle?.let(::encode),
                    ),
                "type" to "public-key",
                "clientExtensionResults" to emptyMap<String, Any>(),
                "authenticatorAttachment" to "platform",
            ),
        )
    }

    private fun decode(node: JsonNode): ByteArray = Base64.getUrlDecoder().decode(node.asString())

    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
