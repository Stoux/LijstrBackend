package nl.lijstr.integrations.secret

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SecretsTest {
    @Test
    fun `encrypts with a fresh iv and decrypts back`() {
        val box = SecretBox("app-key")
        val a = box.encrypt("api-key-123")
        val b = box.encrypt("api-key-123")
        assertFalse(a.contentEquals(b))
        assertEquals("api-key-123", box.decrypt(a))
        assertFalse(String(a).contains("api-key-123"))
    }

    @Test
    fun `another app key can't read it`() {
        val sealed = SecretBox("app-key").encrypt("api-key-123")
        assertThrows<javax.crypto.AEADBadTagException> { SecretBox("other-key").decrypt(sealed) }
    }

    @Test
    fun `without an app key nothing is encrypted`() {
        val box = SecretBox(" ")
        assertFalse(box.enabled)
        val e = assertThrows<ApiException> { box.encrypt("x") }
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `webhook tokens are url safe, random and stored as a hash`() {
        val a = WebhookTokens.generate()
        assertTrue(a.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(a, WebhookTokens.generate())
        assertContentEquals(WebhookTokens.hash(a), WebhookTokens.hash(a))
        assertEquals(32, WebhookTokens.hash(a).size)
    }
}
