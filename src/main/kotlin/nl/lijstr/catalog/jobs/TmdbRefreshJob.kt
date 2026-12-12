package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbKind
import nl.lijstr.catalog.sync.RefreshTier
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.Condition
import org.jooq.DSLContext
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * Refreshes titles from TMDB by tier (airing shows daily, recent movies weekly, the rest monthly),
 * plus every title in TMDB's `/changes` feed since yesterday.
 */
@Component
class TmdbRefreshJob(
    private val dsl: DSLContext,
    private val tmdb: TmdbClient,
    private val sync: CatalogSync,
) {
    internal var clock: Clock = Clock.systemUTC()

    fun run(maxTitles: Int = MAX_TITLES): Map<String, Any> {
        if (!tmdb.enabled) return mapOf("skipped" to "no TMDB key")
        val today = LocalDate.now(clock)
        val changed = TmdbKind.entries.associateWith { tmdb.changes(it, today.minusDays(1), today).toSet() }
        val now = OffsetDateTime.now(clock)
        val changedRows = changedTitles(changed, now)
        val dueRows = dueTitles(now, maxTitles)
        val todo = (changedRows + dueRows).distinctBy { it.id }.take(maxTitles)
        val stored =
            todo.mapNotNull { t ->
                when (t.kind) {
                    TitleKind.MOVIE -> sync.syncMovie(t.tmdbId)
                    TitleKind.SHOW -> sync.syncShow(t.tmdbId)
                }
            }
        sync.announce(stored.toSet())
        val gone = todo.size - stored.size
        return mapOf(
            "changed" to changedRows.size,
            "due" to dueRows.size,
            "refreshed" to todo.size - gone,
            "gone" to gone,
        )
    }

    /** Ours among TMDB's changes, unless already refreshed today. */
    private fun changedTitles(
        changed: Map<TmdbKind, Set<Long>>,
        now: OffsetDateTime,
    ): List<Due> {
        val movies = changed[TmdbKind.MOVIE].orEmpty().map(Long::toInt)
        val shows = changed[TmdbKind.SHOW].orEmpty().map(Long::toInt)
        val ours =
            TITLE.KIND
                .eq(TitleKind.MOVIE.db)
                .and(TITLE.TMDB_ID.`in`(movies))
                .or(TITLE.KIND.eq(TitleKind.SHOW.db).and(TITLE.TMDB_ID.`in`(shows)))
        return select(ours.and(TITLE.REFRESHED_AT.lt(now.minus(SLACK))), Int.MAX_VALUE)
    }

    private fun dueTitles(
        now: OffsetDateTime,
        limit: Int,
    ): List<Due> {
        val due =
            RefreshTier.entries.fold<RefreshTier, Condition>(TITLE.REFRESHED_AT.isNull) { c, tier ->
                c.or(tierIs(tier).and(TITLE.REFRESHED_AT.lt(now.minus(tier.interval).plus(SLACK))))
            }
        return select(due, limit)
    }

    private fun select(
        where: Condition,
        limit: Int,
    ): List<Due> =
        dsl
            .select(TITLE.ID, TITLE.KIND, TITLE.TMDB_ID)
            .from(TITLE)
            .where(where)
            .orderBy(TITLE.REFRESH_TIER.asc().nullsLast(), TITLE.REFRESHED_AT.asc().nullsFirst())
            .limit(limit)
            .fetch()
            .map { Due(it.value1()!!, TitleKind.of(it.value2()!!), it.value3()!!.toLong()) }

    private data class Due(
        val id: Long,
        val kind: TitleKind,
        val tmdbId: Long,
    )

    private companion object {
        /** ~30 s of TMDB calls; the rest waits for tomorrow. */
        const val MAX_TITLES = 1_000

        /** Runs drift a little, so "due" starts an hour early. */
        val SLACK: Duration = Duration.ofHours(1)
    }
}
