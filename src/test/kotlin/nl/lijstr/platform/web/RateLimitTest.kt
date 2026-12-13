package nl.lijstr.platform.web

import com.github.benmanes.caffeine.cache.Ticker
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RateLimitTest {
    @Test
    fun `counts per key in a window from the first hit`() {
        val now = AtomicLong()
        val limit = RateLimit(2, Duration.ofMinutes(15), Ticker { now.get() })
        limit.hit("a")
        limit.hit("a")
        assertTrue(limit.exceeded("a"))
        assertFalse(limit.exceeded("b"))
        now.addAndGet(Duration.ofMinutes(16).toNanos())
        assertFalse(limit.exceeded("a"))
    }

    @Test
    fun `outside a request the ip is unknown`() {
        assertEquals("unknown", ClientIp.current())
    }
}
