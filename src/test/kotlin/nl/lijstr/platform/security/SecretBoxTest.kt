package nl.lijstr.platform.security

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SecretBoxTest {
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
    fun `a value sealed for one purpose doesn't open as another`() {
        val box = SecretBox("app-key")
        val sealed = box.encrypt("JBSWY3DPEHPK3PXP", "totp")
        assertEquals("JBSWY3DPEHPK3PXP", box.decrypt(sealed, "totp"))
        assertThrows<javax.crypto.AEADBadTagException> { box.decrypt(sealed) }
        assertThrows<javax.crypto.AEADBadTagException> { box.decrypt(sealed, "media") }
    }

    @Test
    fun `without an app key nothing is encrypted`() {
        val box = SecretBox(" ")
        assertFalse(box.enabled)
        val e = assertThrows<ApiException> { box.encrypt("x") }
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, e.errorCode)
    }
}
