package nl.lijstr.stats.calculation

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import kotlin.math.roundToInt

/** The stats period switch (calculations.md §10): 12 months back, this calendar year, or everything. */
@Schema(enumAsRef = true)
enum class Period(
    @get:JsonValue val code: String,
) {
    TWELVE_MONTHS("12m"),
    YEAR("year"),
    ALL("all"),
    ;

    /** First day in the period; null for all. */
    fun from(today: LocalDate): LocalDate? =
        when (this) {
            TWELVE_MONTHS -> today.minusDays(DAYS_IN_YEAR)
            YEAR -> today.withDayOfYear(1)
            ALL -> null
        }

    /** Undated only counts under all; nothing after today counts. */
    fun contains(
        date: LocalDate?,
        today: LocalDate,
    ): Boolean {
        if (date == null) return this == ALL
        val start = from(today)
        return !date.isAfter(today) && (start == null || !date.isBefore(start))
    }

    companion object {
        private const val DAYS_IN_YEAR = 365L

        fun of(code: String): Period = entries.firstOrNull { it.code == code } ?: TWELVE_MONTHS
    }
}

/** The Alles / Films / Series toggle. */
@Schema(enumAsRef = true)
enum class StatsType(
    @get:JsonValue val code: String,
) {
    ALL("all"),
    MOVIE("movie"),
    SHOW("show"),
    ;

    fun includes(show: Boolean): Boolean = this == ALL || (this == SHOW) == show

    companion object {
        fun of(code: String): StatsType = entries.firstOrNull { it.code == code } ?: ALL
    }
}

/** One watch: a movie, a whole show, or an episode ([episodeId]). [date] null = undated. */
data class WatchFact(
    val userId: Long,
    val titleId: Long,
    val show: Boolean,
    val episodeId: Long?,
    val date: LocalDate?,
    val minutes: Int,
    val whereKind: String?,
    val connectionId: Long?,
)

/** A latest score: a film's rating, or a show's series score (explicit or calculated), dated when given. */
data class ScoreFact(
    val userId: Long,
    val titleId: Long,
    val show: Boolean,
    val score: Double,
    val date: LocalDate,
    val review: Boolean = false,
)

/** Catalog facts the blocks need. */
data class TitleFacts(
    val genres: List<Int> = emptyList(),
    val imdb: Double? = null,
    val year: Int? = null,
)

/** Where a person stands with a show: for "uitgekeken / gestopt / begonnen". */
data class ShowOutcome(
    val userId: Long,
    val titleId: Long,
    val finished: Boolean,
    val stopped: Boolean,
    val firstAt: LocalDate?,
    val lastAt: LocalDate?,
    /** Progress text as the show list shows it ("S2E5", "✓"). */
    val progress: String? = null,
    val seasons: Int = 0,
    val episodes: Int = 0,
)

object Minutes {
    const val FILM_FALLBACK = 115
    const val EPISODE_FALLBACK = 45

    /** Real runtime, else the fallback; a partial watch ("Eerder afgezet") counts half. */
    fun of(
        runtime: Int?,
        episode: Boolean,
        partial: Boolean,
    ): Int {
        val full = runtime?.takeIf { it > 0 } ?: if (episode) EPISODE_FALLBACK else FILM_FALLBACK
        return if (partial) (full / 2.0).roundToInt() else full
    }
}

/** Mean rounded to one decimal; null when empty. */
fun Collection<Double>.mean1(): Double? = if (isEmpty()) null else (average() * TENTH).roundToInt() / TENTH

private const val TENTH = 10.0
