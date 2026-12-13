package nl.lijstr.catalog

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * Seasons and episodes for other modules. Every `season` / `number` here is in the show's
 * **effective order**: aired, or the TMDB episode group an admin picked. Episodes a group leaves
 * out aren't in it. Season 0 = specials.
 */
interface ShowCatalog {
    /**
     * All seasons and episodes of a show in effective order; syncs them from TMDB first when the
     * show only had the cheap pass so far. Null for an unknown id or a movie.
     */
    fun episodes(
        titleId: Long,
        lang: Lang,
    ): ShowEpisodes?

    /** The light per-show episode list for snapshots, in effective order. Movies and unknown ids are left out. */
    fun episodeSkeletons(titleIds: Collection<Long>): Map<Long, List<EpisodeSkeleton>>

    /** Episode id to its show's title id; unknown ids are left out. */
    fun showsOf(episodeIds: Collection<Long>): Map<Long, Long>

    /**
     * Per show, stored season number to season id (season ratings and states hang on these; season
     * n in a group order is the stored season numbered n). Movies and unknown ids are left out.
     */
    fun seasonIds(titleIds: Collection<Long>): Map<Long, Map<Int, Long>>

    /** Episodes of these shows airing in [from]..[to] (NL dates, inclusive), by air moment. */
    fun airing(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Airing>

    /** Releases of these movies in [from]..[to] (inclusive), by date. */
    fun releases(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Release>
}

/** Show part of [FilmMeta] and [TitleDetailMeta]; null for movies. */
data class ShowMeta(
    /** returning, ended or canceled. */
    val status: String?,
    /** TMDB network ids, main one first; names in [ListMeta.networks] / [TitleDetailMeta.networks]. */
    val networks: List<Int>,
    /** Watched out of order: progress is a percentage. */
    val anthology: Boolean,
    /** `aired`, or the name of the picked TMDB episode group. */
    val order: String,
    /** Main seasons (not specials) in the effective order. */
    val seasons: Int,
    /** First main-season episode that hasn't aired yet. */
    val nextEpisode: EpisodeAir?,
)

data class EpisodeAir(
    val id: Long,
    val season: Int,
    val number: Int,
    /** NL date. */
    val airDate: LocalDate?,
    /** Exact moment when TVmaze knows it (broadcasts), else null. */
    val airAt: OffsetDateTime?,
)

data class NetworkRef(
    val id: Int,
    val name: String,
    val logo: String?,
)

data class ShowEpisodes(
    /** `aired`, or the name of the picked TMDB episode group. */
    val order: String,
    val seasons: List<SeasonMeta>,
    val episodes: List<EpisodeMeta>,
)

data class SeasonMeta(
    val number: Int,
    /** TMDB's season name, or the group's ("Part 1"). */
    val name: String?,
    /** First air date of the season. */
    val airDate: LocalDate?,
    val poster: String?,
    val episodes: Int,
    /** TMDB's season score; null without votes or in an episode group's order. */
    val tmdb: BigDecimal? = null,
)

data class EpisodeMeta(
    val id: Long,
    val season: Int,
    val number: Int,
    /** English: TMDB rarely has Dutch episode titles. */
    val name: String?,
    val overview: String?,
    val airDate: LocalDate?,
    val airAt: OffsetDateTime?,
    val runtime: Int?,
    val still: String?,
    val imdb: BigDecimal?,
    val imdbVotes: Int?,
    val tmdb: BigDecimal? = null,
    val tmdbVotes: Int? = null,
) {
    val special: Boolean get() = season == 0
}

data class EpisodeSkeleton(
    val id: Long,
    val s: Int,
    val e: Int,
    val airDate: LocalDate?,
    val special: Boolean,
)

data class Airing(
    val titleId: Long,
    val episodeId: Long,
    val season: Int,
    val number: Int,
    val airDate: LocalDate,
    /** Exact moment when TVmaze knows it; else an all-day item on [airDate]. */
    val airAt: OffsetDateTime?,
    /** First episode of a season (season 1 = series premiere). */
    val premiere: Boolean,
)

data class Release(
    val titleId: Long,
    val date: LocalDate,
)
