package nl.lijstr.platform.sse

import nl.lijstr.platform.security.Signer
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class SseHubTest {
    @Test
    fun `streams per topic, close hooks run once`() {
        val hub = SseHub()
        var closed = 0
        hub.subscribe("a", "hello", mapOf("n" to 1)) { closed++ }
        hub.subscribe("a")
        hub.subscribe("b")
        assertEquals(2, hub.subscribers("a"))
        hub.publish("a", "news", mapOf("n" to 2))
        hub.publish("nobody", "news", mapOf("n" to 3))
        hub.heartbeat()
        hub.close("a")
        hub.close("a")
        assertEquals(1, closed)
        assertEquals(0, hub.subscribers("a"))
        assertEquals(1, hub.subscribers("b"))
    }

    @Test
    fun `signed tokens survive only untouched, and only with the same key`() {
        val signer = Signer("app-key")
        val token = signer.sign("12-34")
        assertEquals("12-34", signer.verify(token))
        assertEquals("12-34", Signer("app-key").verify(token))
        assertNull(Signer("other-key").verify(token))
        assertNull(signer.verify(token.replace("12-34", "12-35")))
        assertNull(signer.verify("no-signature"))
        assertNull(signer.verify(".abc"))
        // Without an app key a random one per boot.
        assertNotEquals(Signer("").sign("x"), Signer("").sign("x"))
    }
}
