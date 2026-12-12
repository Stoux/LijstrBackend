package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.order.EpisodeOrders
import nl.lijstr.catalog.read.ShowQueries
import nl.lijstr.catalog.sync.RefreshTier
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.Condition
import org.jooq.DSLContext
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Full seasons and episodes for shows in the catalog (the cheap pass only stores seasons). Shows
 * without episodes first, then airing shows daily, the rest with their tier.
 */
@Component
class EpisodeSyncJob(
    private val dsl: DSLContext,
    private val sync: CatalogSync,
    private val orders: EpisodeOrders,
) {
    internal var clock: Clock = Clock.systemUTC()

    fun run(maxShows: Int = MAX_SHOWS): Map<String, Any> {
        if (!sync.enabled) return mapOf("skipped" to "no TMDB key")
        val now = OffsetDateTime.now(clock)
        val due =
            RefreshTier.entries.fold<RefreshTier, Condition>(TITLE.EPISODES_SYNCED_AT.isNull) { c, tier ->
                c.or(tierIs(tier).and(TITLE.EPISODES_SYNCED_AT.lt(now.minus(tier.interval).plus(SLACK))))
            }
        val shows =
            dsl
                .select(TITLE.ID, TITLE.TMDB_ID, TITLE.EPISODE_ORDER)
                .from(TITLE)
                .where(TITLE.KIND.eq(TitleKind.SHOW.db), due)
                .orderBy(TITLE.EPISODES_SYNCED_AT.asc().nullsFirst(), TITLE.REFRESH_TIER.asc().nullsLast())
                .limit(maxShows)
                .fetch()
        shows.forEach { show ->
            val numbers =
                dsl
                    .select(SEASON.NUMBER)
                    .from(SEASON)
                    .where(SEASON.TITLE_ID.eq(show.value1()))
                    .orderBy(SEASON.NUMBER)
                    .fetch(SEASON.NUMBER)
                    .mapNotNull { it?.toInt() }
            sync.syncEpisodes(show.value1()!!, show.value2()!!.toLong(), numbers)
            // New episodes get their place in a picked group order.
            if (show.value3() != ShowQueries.AIRED) orders.refresh(show.value1()!!)
        }
        sync.announce(shows.mapNotNull { it.value1() }.toSet())
        return mapOf("shows" to shows.size)
    }

    private companion object {
        const val MAX_SHOWS = 200
        val SLACK: Duration = Duration.ofHours(1)
    }
}
