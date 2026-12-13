package nl.lijstr.catalog.sync

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Everything we store about a title, mapped from TMDB, before it hits the database. */
data class TitleSnapshot(
    val kind: TitleKind,
    val tmdbId: Int,
    val imdbId: String?,
    val tvdbId: Long?,
    val originalTitle: String,
    val originalLanguage: String?,
    val releaseDate: LocalDate?,
    val runtimeMin: Int?,
    val status: String?,
    val nlCertification: String?,
    val posterPath: String?,
    val backdropPath: String?,
    val logoPath: String?,
    val texts: Map<Lang, TextSnapshot>,
    val genres: List<GenreSnapshot>,
    val credits: List<CreditSnapshot>,
    val videos: List<VideoSnapshot>,
    val providers: List<ProviderSnapshot>,
    val seasons: List<SeasonSnapshot>,
    val refreshTier: RefreshTier,
    /** Shows only, in TMDB's order. */
    val networks: List<NetworkSnapshot> = emptyList(),
) {
    val year: Int? get() = releaseDate?.year
}

/** [title] null = TMDB has no title in that language. */
data class TextSnapshot(
    val title: String?,
    val overview: String?,
    val tagline: String?,
)

data class GenreSnapshot(
    val id: Int,
    val nameEn: String,
)

data class CreditSnapshot(
    val personTmdbId: Int,
    val name: String,
    val profilePath: String?,
    val role: CreditRole,
    val character: String?,
    val ord: Int?,
)

enum class CreditRole(
    val db: String,
) {
    CAST("cast"),
    DIRECTOR("director"),
    WRITER("writer"),
    CREATOR("creator"),
}

data class VideoSnapshot(
    val youtubeKey: String,
    val lang: String?,
    val kind: String,
    val official: Boolean,
)

data class ProviderSnapshot(
    val id: Int,
    val name: String,
    val logoPath: String?,
    val offer: String,
)

data class NetworkSnapshot(
    val id: Int,
    val name: String,
    val logoPath: String?,
)

data class SeasonSnapshot(
    val number: Int,
    val name: String?,
    val airDate: LocalDate?,
    val episodeCount: Int?,
    val posterPath: String?,
    /** TMDB's vote average; null without votes. */
    val tmdbRating: BigDecimal? = null,
)

data class EpisodeSnapshot(
    val season: Int,
    val number: Int,
    val name: String?,
    val overview: String?,
    val airDate: LocalDate?,
    val runtimeMin: Int?,
    val stillPath: String?,
    /** TMDB's vote average and count; null without votes. */
    val tmdbRating: BigDecimal? = null,
    val tmdbVotes: Int? = null,
)

/** How often a title is refreshed from TMDB; `/changes` catches edits in between. */
enum class RefreshTier(
    unit: ChronoUnit,
) {
    DAILY(ChronoUnit.DAYS),
    WEEKLY(ChronoUnit.WEEKS),
    MONTHLY(ChronoUnit.MONTHS),
    ;

    val interval: Duration = unit.duration

    /** 1 = daily, 2 = weekly, 3 = monthly in `title.refresh_tier`. */
    val db: Short get() = (ordinal + 1).toShort()

    companion object {
        private const val RECENT_MOVIE_DAYS = 365L
        private const val AIRING_DAYS = 30L

        fun of(db: Short?): RefreshTier = entries.firstOrNull { it.db == db } ?: MONTHLY

        /** Airing and upcoming shows daily, recent and upcoming movies weekly, the rest monthly. */
        fun movie(
            releaseDate: LocalDate?,
            today: LocalDate,
        ): RefreshTier {
            val recent = releaseDate == null || releaseDate.isAfter(today.minusDays(RECENT_MOVIE_DAYS))
            return if (recent) WEEKLY else MONTHLY
        }

        fun show(
            hasNextEpisode: Boolean,
            lastAired: LocalDate?,
            today: LocalDate,
        ): RefreshTier {
            val airing = lastAired != null && lastAired.isAfter(today.minusDays(AIRING_DAYS))
            return if (hasNextEpisode || airing) DAILY else MONTHLY
        }
    }
}
