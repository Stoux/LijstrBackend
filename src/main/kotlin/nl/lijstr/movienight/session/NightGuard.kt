package nl.lijstr.movienight.session

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.web.ClientIp
import nl.lijstr.platform.web.RateLimit
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Against guessing codes: per IP, 20 lookups of an unknown or closed code and 10 guest joins per
 * 15 minutes; at most [MAX_GUESTS] guests in a night at once.
 */
@Component
class NightGuard {
    private val misses = RateLimit(MISSES, WINDOW)
    private val joins = RateLimit(JOINS, WINDOW)

    /** Before looking a code up: too many misses from here is a 429. */
    fun lookup() {
        if (misses.exceeded(ClientIp.current())) throw ApiException(ErrorCode.RATE_LIMITED)
    }

    /** An unknown or closed code: counts, and the same 404 for both. */
    fun miss(): Nothing {
        misses.hit(ClientIp.current())
        throw ApiException(ErrorCode.NOT_FOUND)
    }

    fun guestJoin(guests: Int) {
        val ip = ClientIp.current()
        if (joins.exceeded(ip)) throw ApiException(ErrorCode.RATE_LIMITED)
        joins.hit(ip)
        if (guests >= MAX_GUESTS) throw ApiException(ErrorCode.MOVIE_NIGHT_FULL)
    }

    companion object {
        const val MAX_GUESTS = 12
        private const val MISSES = 20
        private const val JOINS = 10
        private val WINDOW: Duration = Duration.ofMinutes(15)
    }
}
