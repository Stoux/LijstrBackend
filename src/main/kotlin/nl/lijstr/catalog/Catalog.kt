package nl.lijstr.catalog

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * The catalog for other modules: metadata, search, discover, people and external history. Titles
 * always come with [FilmMeta.title] + [FilmMeta.subtitle] from [TitleDisplay] in the asked language.
 * Without a TMDB key (TMDB off) the live lookups answer empty or null, and only titles already in
 * the catalog resolve.
 */
interface Catalog {
    /** List metadata for many titles plus the id-to-name maps the rows point into. Unknown ids are left out. */
    fun listMeta(
        ids: Collection<Long>,
        lang: Lang,
    ): ListMeta

    /** Everything the title page shows from the catalog; null for an unknown id. */
    fun detail(
        id: Long,
        lang: Lang,
    ): TitleDetailMeta?

    /** Local trigram search over the original, Dutch and English titles; best match first. */
    fun search(
        query: String,
        lang: Lang,
        kind: TitleKind? = null,
        limit: Int = DEFAULT_LIMIT,
    ): List<FilmMeta>

    /** TMDB search (cached), with our id where the title is already in the catalog. */
    fun searchTmdb(
        query: String,
        lang: Lang,
        kind: TitleKind? = null,
    ): List<TmdbCard>

    /** A TMDB discover shelf (cached), NL region. */
    fun shelf(
        shelf: Shelf,
        kind: TitleKind,
        lang: Lang,
    ): List<TmdbCard>

    /**
     * Our id for a TMDB title, pulling it into the catalog when new; `not_found` when TMDB doesn't
     * know it, `service_unavailable` with reason `tmdb_off` for a new title while TMDB is off.
     */
    fun ensureTitle(
        kind: TitleKind,
        tmdbId: Long,
    ): Long

    /**
     * Our id for a title known by TMDB and/or IMDb id (media servers give either), pulled in when new;
     * null when neither id leads to a TMDB title of that kind.
     */
    fun ensureTitle(
        kind: TitleKind,
        tmdbId: Long?,
        imdbId: String?,
    ): Long?

    /** Our episode id by season and number; fetches the show's episodes once when it isn't there yet. */
    fun episode(
        titleId: Long,
        season: Int,
        number: Int,
    ): Long?

    /** A person's full filmography, live from TMDB (cached), with our ids where we have the title. */
    fun person(
        tmdbPersonId: Long,
        lang: Lang,
    ): PersonCredits?

    /** Data changes and external score moves of a title, newest first. */
    fun timeline(titleId: Long): List<ExternalTimelineRow>

    /** Season, number and name of these episodes; unknown ids are left out. */
    fun episodeRefs(ids: Collection<Long>): Map<Long, EpisodeRef>

    companion object {
        const val DEFAULT_LIMIT = 20
    }
}

/** Single facts by id in one query, for callers that don't need whole cards (listMeta builds those). */
interface TitleBasics {
    /** Film or series; unknown ids are left out. */
    fun kinds(ids: Collection<Long>): Map<Long, TitleKind>

    /** The films among [ids]. */
    fun movies(ids: Collection<Long>): Set<Long> = kinds(ids).filterValues { it == TitleKind.MOVIE }.keys

    /** IMDb rating; titles without one are left out. */
    fun imdb(ids: Collection<Long>): Map<Long, Double>
}

/** When titles showed up on NL providers, for "Nieuw op NL-diensten". */
interface ProviderArrivals {
    /** Of [ids]: the latest NL streaming provider (flatrate or free) each showed up on after [since]. */
    fun since(
        ids: Collection<Long>,
        since: OffsetDateTime,
    ): Map<Long, ProviderArrival>
}

/** Actors, directors and other crew by name, live from TMDB (cached); empty while TMDB is off. */
interface PeopleSearch {
    fun people(
        query: String,
        lang: Lang,
    ): List<PersonCard>
}

data class PersonCard(
    val tmdbId: Long,
    val name: String,
    val profile: String?,
    /** TMDB's department, lowercase: acting, directing, writing... */
    val department: String?,
    /** A few titles people know them from. */
    val knownFor: List<String>,
)

/** Published after a sync or job changed catalog data of these titles (lists cache on it). */
data class TitlesRefreshed(
    val titleIds: Set<Long>,
)

data class FilmMeta(
    val id: Long,
    val kind: TitleKind,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val runtime: Int?,
    val imdb: BigDecimal?,
    val imdbVotes: Int?,
    val mc: Int?,
    /** TMDB path, like [poster]. */
    val backdrop: String?,
    val genres: List<Int>,
    /** NL flatrate provider ids. */
    val providers: List<Int>,
    /** Our person ids: directors, then the top 8 cast. */
    val people: List<Long>,
    /** Shows only. */
    val show: ShowMeta? = null,
)

data class ListMeta(
    val titles: Map<Long, FilmMeta>,
    val people: Map<Long, String>,
    val genres: Map<Int, String>,
    val providers: Map<Int, ProviderRef>,
    /** Networks the shows in [titles] point to. */
    val networks: Map<Int, NetworkRef> = emptyMap(),
)

data class ProviderRef(
    val id: Int,
    val name: String,
    val logo: String?,
)

/** A title new on an NL streaming provider ("Nieuw op Netflix"). */
data class ProviderArrival(
    val provider: ProviderRef,
    val at: OffsetDateTime,
)

data class GenreRef(
    val id: Int,
    val name: String,
)

data class ImdbScore(
    val rating: BigDecimal,
    val votes: Int?,
)

data class ProviderOffer(
    val id: Int,
    val name: String,
    val logo: String?,
    /** flatrate, rent, buy or free. */
    val offer: String,
)

data class CastMember(
    val personId: Long,
    val tmdbId: Int,
    val name: String,
    val character: String?,
    val profile: String?,
)

data class CrewMember(
    val personId: Long,
    val tmdbId: Int,
    val name: String,
    /** director, writer or creator. */
    val job: String,
    val profile: String?,
)

data class VideoRef(
    val key: String,
    val lang: String?,
    val kind: String?,
    val official: Boolean,
)

data class TitleDetailMeta(
    val card: FilmMeta,
    val originalTitle: String,
    /** ISO 639-1, as TMDB has it. */
    val originalLanguage: String?,
    val releaseDate: LocalDate?,
    val overview: String?,
    val tagline: String?,
    val certification: String?,
    val backdrop: String?,
    val logo: String?,
    val genres: List<GenreRef>,
    val imdb: ImdbScore?,
    val mc: Int?,
    val rt: Int?,
    val letterboxd: BigDecimal?,
    val providers: List<ProviderOffer>,
    /** Top 20 by billing. */
    val cast: List<CastMember>,
    /** Directors, writers and (shows) creators. */
    val crew: List<CrewMember>,
    val videos: List<VideoRef>,
    /** Shows only, in the order of [ShowMeta.networks]. */
    val networks: List<NetworkRef> = emptyList(),
)

/** A TMDB search or shelf hit. */
data class TmdbCard(
    val tmdbId: Long,
    val kind: TitleKind,
    /** Our title id when it's in the catalog. */
    val id: Long?,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
)

enum class Shelf {
    TRENDING,
    POPULAR,
    UPCOMING,
    TOP,
}

data class PersonCredits(
    val tmdbId: Long,
    val name: String,
    val profile: String?,
    val bio: String?,
    /** Newest first. */
    val credits: List<PersonCredit>,
    /** Our id when they're in a stored cast or crew; null for someone only TMDB knows. */
    val personId: Long? = null,
)

data class PersonCredit(
    val tmdbId: Long,
    val kind: TitleKind,
    val id: Long?,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    /** cast or crew. */
    val role: String,
    val character: String?,
    val job: String?,
)

/** `kind` field: a data change (`field`, `from`, `to`); `score`: an external score (`source`, `value`, `previous`). */
data class EpisodeRef(
    val id: Long,
    val season: Int,
    val number: Int,
    val name: String?,
)

data class ExternalTimelineRow(
    val at: OffsetDateTime,
    val kind: String,
    val field: String? = null,
    val from: String? = null,
    val to: String? = null,
    val source: String? = null,
    val value: BigDecimal? = null,
    val previous: BigDecimal? = null,
)
