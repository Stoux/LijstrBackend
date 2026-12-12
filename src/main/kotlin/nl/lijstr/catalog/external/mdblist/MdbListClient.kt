package nl.lijstr.catalog.external.mdblist

import nl.lijstr.catalog.external.ExternalApi
import org.springframework.http.HttpMethod
import org.springframework.web.util.UriBuilder
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

/**
 * MDBList (free tier), only for the critic scores. Batch lookups by TMDB id, so a night's work is a
 * handful of calls. Keeps to [dailyBudget] per UTC day and stops early when MDBList reports fewer
 * requests left than that. Off without a key.
 */
class MdbListClient(
    private val api: ExternalApi,
    private val apiKey: String,
    private val dailyBudget: Int,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val usedToday = AtomicInteger()

    @Volatile private var day: LocalDate = today()

    @Volatile private var remainingReported: Int? = null

    val enabled: Boolean get() = apiKey.isNotBlank()

    fun remainingToday(): Int {
        rollDay()
        val own = dailyBudget - usedToday.get()
        return remainingReported?.let { minOf(it, own) } ?: own
    }

    /** Scores for up to [BATCH_SIZE] TMDB ids per call; titles MDBList doesn't know are left out. */
    fun scores(
        kind: MdbListKind,
        tmdbIds: List<Long>,
    ): List<MdbListScores> =
        tmdbIds.chunked(BATCH_SIZE).flatMap { chunk ->
            if (remainingToday() <= 0) throw MdbListQuotaException()
            usedToday.incrementAndGet()
            val uri = { b: UriBuilder -> b.path("/tmdb/{kind}").queryParam("apikey", apiKey).build(kind.path) }
            val response = api.send(HttpMethod.POST, uri, mapOf("ids" to chunk)) ?: return@flatMap emptyList()
            response.headers
                .getFirst(REMAINING_HEADER)
                ?.toIntOrNull()
                ?.let { remainingReported = it }
            api.mapper
                .readValue(response.body, Array<MdbListItem>::class.java)
                .mapNotNull { it.toScores() }
        }

    private fun rollDay() {
        val now = today()
        if (now != day) {
            synchronized(this) {
                if (now != day) {
                    day = now
                    usedToday.set(0)
                    remainingReported = null
                }
            }
        }
    }

    private fun today() = LocalDate.now(clock.withZone(ZoneOffset.UTC))

    companion object {
        /** Documented maximum for the batch media endpoint. */
        const val BATCH_SIZE = 200
        private const val REMAINING_HEADER = "X-RateLimit-Remaining"
    }
}

enum class MdbListKind(
    val path: String,
) {
    MOVIE("movie"),
    SHOW("show"),
}

class MdbListQuotaException : RuntimeException("MDBList daily budget used up")

data class MdbListScores(
    val tmdbId: Long?,
    val imdbId: String?,
    val metacritic: Int?,
    val rottenTomatoes: Int?,
    val letterboxd: BigDecimal?,
)

data class MdbListItem(
    val id: Long? = null,
    val imdbId: String? = null,
    val ids: MdbListIds? = null,
    val ratings: List<MdbListRating> = emptyList(),
) {
    fun toScores(): MdbListScores? {
        val tmdb = ids?.tmdb ?: id
        val imdb = imdbId ?: ids?.imdb
        if (tmdb == null && imdb == null) return null

        fun value(source: String) = ratings.firstOrNull { it.source == source }?.value
        return MdbListScores(
            tmdbId = tmdb,
            imdbId = imdb,
            metacritic = value("metacritic")?.toInt(),
            rottenTomatoes = value("tomatoes")?.toInt(),
            letterboxd = value("letterboxd")?.let { BigDecimal.valueOf(it).setScale(1, RoundingMode.HALF_UP) },
        )
    }
}

data class MdbListIds(
    val imdb: String? = null,
    val tmdb: Long? = null,
)

data class MdbListRating(
    val source: String,
    val value: Double? = null,
)
