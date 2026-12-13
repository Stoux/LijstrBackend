package nl.lijstr.opinions.series

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the session-less iCal URL from being hammered or guessed at: a fixed hourly window per
 * token and per IP, in memory (one instance). Calendar apps poll a few times an hour at most.
 */
@Component
class FeedThrottle {
    private val hits: Cache<String, AtomicInteger> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(WINDOW)
            .maximumSize(KEYS)
            .build()

    fun check(
        token: String,
        ip: String,
    ) {
        val over = count("token:$token") > PER_TOKEN || count("ip:$ip") > PER_IP
        if (over) throw ApiException(ErrorCode.RATE_LIMITED, "Too many calendar requests")
    }

    private fun count(key: String) = hits.get(key) { AtomicInteger() }.incrementAndGet()

    private companion object {
        val WINDOW: Duration = Duration.ofHours(1)
        const val PER_TOKEN = 30
        const val PER_IP = 120
        const val KEYS = 10_000L
    }
}
