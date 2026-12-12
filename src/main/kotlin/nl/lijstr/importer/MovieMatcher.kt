package nl.lijstr.importer

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.TransientDataAccessException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

data class MatchResult(
    /** Old movie id to title id. */
    val titles: Map<Long, Long>,
    val unmatched: List<UnmatchedMovie>,
    val yearDiffs: List<YearDiff>,
    val fetched: Int,
    val reused: Int,
)

data class YearDiff(
    val movieId: Long,
    val oldYear: Int,
    val tmdbYear: Int,
)

/**
 * Old movies to catalog titles: IMDb id via TMDB `/find`, then a full TMDB fetch under the old id.
 * Titles already in the catalog are reused unless [refresh] is set, so a re-run is quick.
 */
class MovieMatcher(
    private val sync: CatalogSync,
    private val dsl: DSLContext,
    private val refresh: Boolean,
    private val parallelism: Int,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun match(
        movies: List<LegacyMovie>,
        resolved: Map<Long, Long>,
    ): MatchResult {
        val existing = existingTitles(movies.map { it.id })
        val fetched = AtomicInteger()
        val done = AtomicInteger()
        val gate = Semaphore(parallelism)
        val outcomes =
            Executors.newVirtualThreadPerTaskExecutor().use { pool ->
                movies
                    .map { movie ->
                        pool.submit(
                            Callable {
                                gate.acquire()
                                try {
                                    matchOne(
                                        movie,
                                        resolved,
                                        existing,
                                        fetched,
                                    ).also { progress(done.incrementAndGet(), movies.size) }
                                } finally {
                                    gate.release()
                                }
                            },
                        )
                    }.map { it.get() }
            }
        val titles = outcomes.mapNotNull { o -> o.titleId?.let { o.movie.id to it } }.toMap()
        // One event for the whole run, not one per movie.
        sync.announce(titles.values.toSet())
        return MatchResult(
            titles = titles,
            unmatched = outcomes.filter { it.titleId == null }.map { unmatched(it.movie) },
            yearDiffs = yearDiffs(movies, titles),
            fetched = fetched.get(),
            reused = titles.size - fetched.get(),
        )
    }

    private fun matchOne(
        movie: LegacyMovie,
        resolved: Map<Long, Long>,
        existing: Set<Long>,
        fetched: AtomicInteger,
    ): Outcome {
        val titleId =
            when {
                movie.id in resolved -> resolved[movie.id]
                !refresh && movie.id in existing -> movie.id
                else -> fetch(movie)?.also { fetched.incrementAndGet() }
            }
        if (titleId != null && titleId !in resolved.values) {
            movie.dutchTitle?.takeIf(String::isNotBlank)?.let { sync.fallbackDutchTitle(titleId, it.trim()) }
        }
        return Outcome(movie, titleId)
    }

    private fun fetch(movie: LegacyMovie): Long? {
        val tmdbId = sync.findMovieByImdb(movie.imdbId) ?: return null
        return try {
            sync.syncMovie(tmdbId, preferredId = movie.id)
        } catch (e: DataAccessException) {
            // A deadlock, or two old movies on one TMDB movie racing: once more, alone this time.
            if (e !is TransientDataAccessException && e !is DataIntegrityViolationException) throw e
            synchronized(this) { sync.syncMovie(tmdbId, preferredId = movie.id) }
        }
    }

    private fun unmatched(movie: LegacyMovie) =
        UnmatchedMovie(
            movieId = movie.id,
            imdbId = movie.imdbId,
            title = movie.title ?: movie.imdbId,
            year = movie.year,
            candidates = movie.title?.let { sync.movieCandidates(it, movie.year) }.orEmpty(),
        )

    private fun existingTitles(ids: List<Long>): Set<Long> =
        dsl
            .select(TITLE.ID)
            .from(TITLE)
            .where(TITLE.ID.`in`(ids), TITLE.KIND.eq("movie"))
            .fetch(TITLE.ID)
            .filterNotNull()
            .toSet()

    private fun yearDiffs(
        movies: List<LegacyMovie>,
        titles: Map<Long, Long>,
    ): List<YearDiff> {
        val years =
            dsl
                .select(TITLE.ID, TITLE.YEAR)
                .from(TITLE)
                .where(TITLE.ID.`in`(titles.values))
                .fetch()
                .associate { it.value1()!! to it.value2()?.toInt() }
        return movies.mapNotNull { m ->
            val tmdbYear = titles[m.id]?.let { years[it] }
            if (m.year != null && tmdbYear != null &&
                abs(m.year - tmdbYear) > 1
            ) {
                YearDiff(m.id, m.year, tmdbYear)
            } else {
                null
            }
        }
    }

    private fun progress(
        done: Int,
        total: Int,
    ) {
        if (done % PROGRESS_EVERY == 0 || done == total) log.info("Matched {}/{} movies", done, total)
    }

    private data class Outcome(
        val movie: LegacyMovie,
        val titleId: Long?,
    )

    private companion object {
        const val PROGRESS_EVERY = 200
    }
}
