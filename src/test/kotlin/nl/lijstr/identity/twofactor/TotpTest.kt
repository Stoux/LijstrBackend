package nl.lijstr.identity.twofactor

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TotpTest {
    // RFC 6238 appendix B, SHA-1 key, last 6 of the 8-digit codes.
    private val rfcKey = "12345678901234567890".toByteArray()

    @Test
    fun `codes match the RFC 6238 test vectors`() {
        assertEquals("287082", Totp.code(rfcKey, Totp.step(59)))
        assertEquals("081804", Totp.code(rfcKey, Totp.step(1_111_111_109)))
        assertEquals("050471", Totp.code(rfcKey, Totp.step(1_111_111_111)))
        assertEquals("005924", Totp.code(rfcKey, Totp.step(1_234_567_890)))
        assertEquals("279037", Totp.code(rfcKey, Totp.step(2_000_000_000)))
    }

    @Test
    fun `a code counts one step either way, once, and never for an older step`() {
        val secret = Base32.encode(rfcKey)
        val now = Totp.step(1_111_111_109)
        val code = Totp.code(rfcKey, now)
        assertEquals(now, Totp.match(secret, code, now, lastStep = 0))
        assertEquals(now, Totp.match(secret, code, now + 1, lastStep = 0))
        assertEquals(now, Totp.match(secret, " ${code.take(3)} ${code.drop(3)} ", now - 1, lastStep = 0))
        assertNull(Totp.match(secret, code, now + 2, lastStep = 0))
        assertNull(Totp.match(secret, code, now, lastStep = now))
        assertNull(Totp.match(secret, "12345", now, lastStep = 0))
        assertNull(Totp.match(secret, "abcdef", now, lastStep = 0))
    }

    @Test
    fun `base32 goes both ways and new secrets are 32 characters`() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Base32.encode(rfcKey))
        assertEquals(String(rfcKey), String(Base32.decode("gezdgnbvgy3tqojqgezdgnbvgy3tqojq")))
        assertTrue(Totp.newSecret().matches(Regex("[A-Z2-7]{32}")))
    }

    @Test
    fun `the uri names Lijstr and the account`() {
        assertEquals(
            "otpauth://totp/Lijstr:anna%20b?secret=ABC&issuer=Lijstr&algorithm=SHA1&digits=6&period=30",
            Totp.uri("Lijstr", "anna b", "ABC"),
        )
    }
}
