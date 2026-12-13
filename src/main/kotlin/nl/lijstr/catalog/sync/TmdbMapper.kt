package nl.lijstr.catalog.sync

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbRelease
import nl.lijstr.catalog.external.tmdb.TmdbReleaseDates
import nl.lijstr.catalog.external.tmdb.TmdbSeason
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.catalog.external.tmdb.TmdbTranslationData
import nl.lijstr.catalog.external.tmdb.TmdbTranslations
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** TMDB responses to [TitleSnapshot]s. Pure, so the rules are easy to test. */
object TmdbMapper {
    private const val NL = "NL"
    private const val THEATRICAL = 3
    private const val DATE_LENGTH = 10

    fun movie(
        m: TmdbMovie,
        today: LocalDate,
    ): TitleSnapshot {
        val nl = translation(m.translations)
        val releaseDate = date(m.releaseDate)
        return TitleSnapshot(
            kind = TitleKind.MOVIE,
            tmdbId = m.id.toInt(),
            imdbId = (m.externalIds?.imdbId ?: m.imdbId).blankToNull(),
            tvdbId = null,
            originalTitle = m.originalTitle,
            originalLanguage = m.originalLanguage.blankToNull(),
            releaseDate = releaseDate,
            runtimeMin = m.runtime?.takeIf { it > 0 },
            status = null,
            nlCertification = movieCertification(m.releaseDates),
            posterPath = m.posterPath,
            backdropPath = m.backdropPath,
            logoPath = TmdbMedia.logo(m.images),
            texts =
                mapOf(
                    Lang.EN to text(m.title, m.overview, m.tagline),
                    Lang.NL to text(nl?.title, nl?.overview, nl?.tagline),
                ),
            genres = m.genres.map { GenreSnapshot(it.id, it.name) },
            credits = TmdbMedia.credits(m.credits, emptyList()),
            videos = TmdbMedia.videos(m.videos),
            providers = TmdbMedia.providers(m.watchProviders?.results?.get(NL)),
            seasons = emptyList(),
            refreshTier = RefreshTier.movie(releaseDate, today),
        )
    }

    fun show(
        s: TmdbShow,
        today: LocalDate,
    ): TitleSnapshot {
        val nl = translation(s.translations)
        return TitleSnapshot(
            kind = TitleKind.SHOW,
            tmdbId = s.id.toInt(),
            imdbId = s.externalIds?.imdbId.blankToNull(),
            tvdbId = s.externalIds?.tvdbId,
            originalTitle = s.originalName,
            originalLanguage = s.originalLanguage.blankToNull(),
            releaseDate = date(s.firstAirDate),
            runtimeMin = s.episodeRunTime.firstOrNull()?.takeIf { it > 0 },
            status = showStatus(s.status),
            nlCertification =
                s.contentRatings
                    ?.results
                    ?.firstOrNull { it.country == NL }
                    ?.rating
                    .blankToNull(),
            posterPath = s.posterPath,
            backdropPath = s.backdropPath,
            logoPath = TmdbMedia.logo(s.images),
            texts =
                mapOf(
                    Lang.EN to text(s.name, s.overview, s.tagline),
                    Lang.NL to text(nl?.name, nl?.overview, nl?.tagline),
                ),
            genres = s.genres.map { GenreSnapshot(it.id, it.name) },
            credits = TmdbMedia.credits(s.credits, s.createdBy),
            videos = TmdbMedia.videos(s.videos),
            providers = TmdbMedia.providers(s.watchProviders?.results?.get(NL)),
            seasons =
                s.seasons.map {
                    SeasonSnapshot(
                        it.seasonNumber,
                        it.name.blankToNull(),
                        date(it.airDate),
                        it.episodeCount,
                        it.posterPath,
                        rating(it.voteAverage),
                    )
                },
            refreshTier = RefreshTier.show(s.nextEpisodeToAir != null, date(s.lastAirDate), today),
            networks = s.networks.map { NetworkSnapshot(it.id, it.name, it.logoPath) },
        )
    }

    fun episodes(seasons: List<TmdbSeason>): List<EpisodeSnapshot> =
        seasons.flatMap { season ->
            season.episodes.map {
                EpisodeSnapshot(
                    season = season.seasonNumber,
                    number = it.episodeNumber,
                    name = it.name.blankToNull(),
                    overview = it.overview.blankToNull(),
                    airDate = date(it.airDate),
                    runtimeMin = it.runtime?.takeIf { r -> r > 0 },
                    stillPath = it.stillPath,
                    tmdbRating = rating(it.voteAverage).takeIf { _ -> (it.voteCount ?: 0) > 0 },
                    tmdbVotes = it.voteCount?.takeIf { n -> n > 0 },
                )
            }
        }

    /** TMDB's 0-10 average with one decimal, like IMDb; 0 means nobody voted. */
    fun rating(voteAverage: Double?): BigDecimal? =
        voteAverage?.takeIf { it > 0 }?.let { BigDecimal.valueOf(it).setScale(1, RoundingMode.HALF_UP) }

    /** TMDB sends "" for unknown dates. */
    fun date(value: String?): LocalDate? =
        value?.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it.take(DATE_LENGTH)) }

    /** Returning, in production, planned and pilots are all still coming. */
    fun showStatus(status: String?): String? =
        when (status) {
            null, "" -> null
            "Ended" -> "ended"
            "Canceled" -> "canceled"
            else -> "returning"
        }

    /** The Dutch texts, Dutch from NL before Dutch from BE. */
    fun translation(translations: TmdbTranslations?): TmdbTranslationData? =
        translations
            ?.translations
            ?.filter { it.language == "nl" }
            ?.sortedByDescending { it.country == NL }
            ?.firstOrNull()
            ?.data

    /** Kijkwijzer: the latest NL release with a rating, theatrical first. */
    fun movieCertification(releaseDates: TmdbReleaseDates?): String? {
        val order = compareBy<TmdbRelease> { it.type != THEATRICAL }.thenByDescending { it.releaseDate.orEmpty() }
        return releaseDates
            ?.results
            ?.firstOrNull { it.country == NL }
            ?.releaseDates
            ?.filter { !it.certification.isNullOrBlank() }
            ?.sortedWith(order)
            ?.firstOrNull()
            ?.certification
    }

    private fun text(
        title: String?,
        overview: String?,
        tagline: String?,
    ) = TextSnapshot(title.blankToNull(), overview.blankToNull(), tagline.blankToNull())
}
