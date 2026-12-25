package nl.lijstr.integrations.secret

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WebhookTokensTest {
    @Test
    fun `webhook tokens are url safe, random and stored as a hash`() {
        val a = WebhookTokens.generate()
        assertTrue(a.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(a, WebhookTokens.generate())
        assertContentEquals(WebhookTokens.hash(a), WebhookTokens.hash(a))
        assertEquals(32, WebhookTokens.hash(a).size)
    }
}
