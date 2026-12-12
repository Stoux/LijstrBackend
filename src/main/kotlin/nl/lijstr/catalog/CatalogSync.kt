package nl.lijstr.catalog

import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbKind
import nl.lijstr.catalog.sync.GenreSnapshot
import nl.lijstr.catalog.sync.GenreStore
import nl.lijstr.catalog.sync.TitleStore
import nl.lijstr.catalog.sync.TmdbMapper
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** Pulls titles from TMDB into the catalog. The entry point for the importer, jobs and on-demand adds. */
@Service
class CatalogSync(
    private val tmdb: TmdbClient,
    private val store: TitleStore,
    private val genreStore: GenreStore,
    private val events: ApplicationEventPublisher,
) {
    private val knownGenres: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    val enabled: Boolean get() = tmdb.enabled

    /** The TMDB movie id for an IMDb id, null when TMDB has no movie for it. */
    fun findMovieByImdb(imdbId: String): Long? = findByImdb(TitleKind.MOVIE, imdbId)

    /** The TMDB id of that kind for an IMDb id. */
    fun findByImdb(
        kind: TitleKind,
        imdbId: String,
    ): Long? {
        val found = tmdb.findByImdbId(imdbId)
        return (if (kind == TitleKind.MOVIE) found.movieResults else found.tvResults).firstOrNull()?.id
    }

    /** Fetches and stores a movie; a new row gets [preferredId]. Null when TMDB doesn't know the id. */
    fun syncMovie(
        tmdbId: Long,
        preferredId: Long? = null,
    ): Long? {
        val movie = tmdb.movie(tmdbId) ?: return null
        val snapshot = TmdbMapper.movie(movie, today())
        ensureGenres(snapshot.genres)
        return store.upsert(snapshot, preferredId)
    }

    /**
     * The catalog id for a TMDB title, pulling it in when it's new (shows get the cheap pass; the
     * episode job fills episodes). Throws `not_found` when TMDB doesn't know the id and
     * `service_unavailable` (reason `tmdb_off`) for a new title without a TMDB key.
     */
    fun ensureTitle(
        kind: TitleKind,
        tmdbId: Long,
    ): Long = findOrPull(kind, tmdbId) ?: throw ApiException(ErrorCode.NOT_FOUND)

    /** [ensureTitle] that answers null when TMDB doesn't know the id. */
    fun findOrPull(
        kind: TitleKind,
        tmdbId: Long,
    ): Long? {
        store.find(kind, tmdbId)?.let { return it }
        if (!enabled) throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "TMDB_API_KEY is not set", reason = TMDB_OFF)
        val id =
            when (kind) {
                TitleKind.MOVIE -> syncMovie(tmdbId)
                TitleKind.SHOW -> syncShow(tmdbId)
            }
        id?.let { announce(setOf(it)) }
        return id
    }

    /**
     * One [TitlesRefreshed] for a whole run: the sync methods don't publish themselves, so a job or
     * the importer calls this once with everything it touched.
     */
    fun announce(titleIds: Set<Long>) {
        if (titleIds.isNotEmpty()) events.publishEvent(TitlesRefreshed(titleIds))
    }

    /** Our title already on that TMDB id, if any. */
    fun existing(
        kind: TitleKind,
        tmdbId: Long,
    ): Long? = store.find(kind, tmdbId)

    /** Re-fetches a title from TMDB now (admin "Vernieuwen"); false when TMDB no longer knows it. */
    fun refresh(titleId: Long): Boolean {
        val (kind, tmdbId) = store.tmdbOf(titleId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        requireTmdb()
        val id =
            when (kind) {
                TitleKind.MOVIE -> syncMovie(tmdbId)
                TitleKind.SHOW -> syncShow(tmdbId)
            }
        id?.let { announce(setOf(it)) }
        return id != null
    }

    /**
     * "Verkeerde match herstellen": the film keeps its id and everyone's opinions, its metadata
     * switches to TMDB movie [tmdbId]. Returns the TMDB id it had. `conflict` reason `tmdb_taken`
     * when another title already is that movie (merge them instead).
     */
    fun rematch(
        titleId: Long,
        tmdbId: Long,
    ): Long {
        val old =
            store.tmdbOf(titleId)?.takeIf { it.first == TitleKind.MOVIE }?.second
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (old == tmdbId) return old
        requireFree(titleId, tmdbId)
        requireTmdb()
        val movie = tmdb.movie(tmdbId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        store.retarget(titleId, tmdbId)
        val snapshot = TmdbMapper.movie(movie, today())
        ensureGenres(snapshot.genres)
        store.upsert(snapshot)
        announce(setOf(titleId))
        return old
    }

    private fun requireFree(
        titleId: Long,
        tmdbId: Long,
    ) {
        val other = store.find(TitleKind.MOVIE, tmdbId)
        if (other != null && other != titleId) {
            throw ApiException(ErrorCode.CONFLICT, "Title $other already is TMDB movie $tmdbId", reason = TMDB_TAKEN)
        }
    }

    private fun requireTmdb() {
        if (!enabled) throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "TMDB_API_KEY is not set", reason = TMDB_OFF)
    }

    /** The old Lijstr Dutch title, used only when TMDB has no Dutch title. */
    fun fallbackDutchTitle(
        titleId: Long,
        dutchTitle: String,
    ) = store.fallbackDutchTitle(titleId, dutchTitle)

    /** The cheap show pass: details and seasons, episodes come later from the episode job. */
    fun syncShow(tmdbId: Long): Long? {
        val show = tmdb.show(tmdbId) ?: return null
        val snapshot = TmdbMapper.show(show, today())
        ensureGenres(snapshot.genres)
        return store.upsert(snapshot)
    }

    /** Full seasons and episodes of a show already in the catalog. */
    fun syncEpisodes(
        titleId: Long,
        tmdbId: Long,
        seasonNumbers: List<Int>,
    ) {
        val seasons = tmdb.seasons(tmdbId, seasonNumbers)
        store.upsertEpisodes(titleId, TmdbMapper.episodes(seasons))
    }

    /** TMDB search hits for the unmatched list: id, title and year. */
    fun movieCandidates(
        query: String,
        year: Int?,
    ): List<TitleCandidate> =
        tmdb
            .search(query, TmdbClient.EN)
            .results
            .filter { it.mediaType == "movie" }
            .map {
                TitleCandidate(
                    it.id,
                    it.title ?: it.originalTitle.orEmpty(),
                    TmdbMapper.date(it.releaseDate)?.year,
                )
            }.sortedBy { c -> if (year != null && c.year == year) 0 else 1 }
            .take(MAX_CANDIDATES)

    private fun ensureGenres(genres: List<GenreSnapshot>) {
        if (knownGenres.isNotEmpty() && genres.all { it.id in knownGenres }) return
        synchronized(knownGenres) { fillGenres(genres) }
    }

    private fun fillGenres(genres: List<GenreSnapshot>) {
        if (knownGenres.isEmpty()) knownGenres += genreStore.known()
        if (genres.all { it.id in knownGenres }) return
        val listed =
            TmdbKind.entries
                .flatMap { kind ->
                    val nl = tmdb.genres(kind, TmdbClient.NL).associate { it.id to it.name }
                    tmdb.genres(kind, TmdbClient.EN).map { it.id to ((nl[it.id] ?: it.name) to it.name) }
                }.toMap()
        // A genre missing from TMDB's lists still needs a row for the foreign key.
        val names = genres.associate { it.id to (it.nameEn to it.nameEn) } + listed
        genreStore.upsert(names)
        knownGenres += names.keys
    }

    private fun today() = LocalDate.now(AMSTERDAM)

    companion object {
        /** `reason` of the `service_unavailable` a new title gets without a TMDB key. */
        const val TMDB_OFF = "tmdb_off"

        /** `reason` of the `conflict` a rematch gets when another title already is that TMDB movie. */
        const val TMDB_TAKEN = "tmdb_taken"
        private val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
        private const val MAX_CANDIDATES = 5
    }
}

data class TitleCandidate(
    val tmdbId: Long,
    val title: String,
    val year: Int?,
)
