package nl.lijstr.catalog.external

import java.time.Duration
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Spaces calls evenly at no more than [permitsPerSecond], shared by every thread using it. */
class RateLimiter(
    permitsPerSecond: Double,
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleep: (Duration) -> Unit = Thread::sleep,
) {
    private val intervalNanos = (NANOS_PER_SECOND / permitsPerSecond).toLong()
    private val lock = ReentrantLock()
    private var nextSlot: Long? = null

    init {
        require(permitsPerSecond > 0) { "permitsPerSecond must be positive" }
    }

    fun acquire() {
        val wait =
            lock.withLock {
                val now = nanoTime()
                val slot = nextSlot?.let { maxOf(it, now) } ?: now
                nextSlot = slot + intervalNanos
                slot - now
            }
        if (wait > 0) sleep(Duration.ofNanos(wait))
    }

    /** Holds every caller back for [duration], e.g. after a 429. */
    fun pause(duration: Duration) {
        lock.withLock {
            val until = nanoTime() + duration.toNanos()
            nextSlot = nextSlot?.let { maxOf(it, until) } ?: until
        }
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
