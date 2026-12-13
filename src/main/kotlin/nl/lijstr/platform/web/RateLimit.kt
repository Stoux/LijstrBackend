package nl.lijstr.platform.web

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * At most [limit] hits per key in a fixed [window] from the key's first hit. In memory: one app
 * instance, and losing the counts on a restart is fine for abuse limits.
 */
class RateLimit(
    private val limit: Int,
    window: Duration,
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val hits: Cache<String, AtomicInteger> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(window)
            .maximumSize(MAX_KEYS)
            .ticker(ticker)
            .build()

    fun exceeded(key: String): Boolean = (hits.getIfPresent(key)?.get() ?: 0) >= limit

    fun hit(key: String) {
        hits.get(key) { AtomicInteger() }.incrementAndGet()
    }

    private companion object {
        const val MAX_KEYS = 100_000L
    }
}

/** The caller's IP (behind the proxies, from X-Forwarded-For via Tomcat); "unknown" outside a request. */
object ClientIp {
    fun current(): String =
        (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request?.remoteAddr ?: "unknown"
}
