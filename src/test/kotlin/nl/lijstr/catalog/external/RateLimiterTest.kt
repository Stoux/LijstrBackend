package nl.lijstr.catalog.external

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import kotlin.test.assertEquals

class RateLimiterTest {
    private var now = 0L
    private val sleeps = mutableListOf<Duration>()
    private val limiter = RateLimiter(4.0, nanoTime = { now }, sleep = { sleeps += it })

    @Test
    fun `spaces calls evenly`() {
        repeat(3) { limiter.acquire() }
        assertEquals(listOf(Duration.ofMillis(250), Duration.ofMillis(500)), sleeps)
    }

    @Test
    fun `no wait once the slot has passed`() {
        limiter.acquire()
        now += Duration.ofSeconds(1).toNanos()
        limiter.acquire()
        assertEquals(emptyList(), sleeps)
    }

    @Test
    fun `pause holds the next caller back`() {
        limiter.pause(Duration.ofSeconds(3))
        limiter.acquire()
        assertEquals(listOf(Duration.ofSeconds(3)), sleeps)
    }

    @Test
    fun `rejects a zero rate`() {
        assertThrows<IllegalArgumentException> { RateLimiter(0.0) }
    }
}
