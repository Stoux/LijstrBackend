package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.catalog.external.tvmaze.TvmazeClient
import nl.lijstr.catalog.sync.RefreshTier
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.time.ZoneOffset

/**
 * Air dates from TVmaze for airing and upcoming shows (the daily tier): its NL date, and the time
 * for broadcasts, win over TMDB for every episode it knows. ~60 calls a day, no key.
 */
@Component
class TvmazeJob(
    private val dsl: DSLContext,
    private val tvmaze: TvmazeClient,
    private val events: ApplicationEventPublisher,
) {
    fun run(): Map<String, Any> {
        val shows =
            dsl
                .select(TITLE.ID, TITLE.IMDB_ID, TITLE.TVMAZE_ID)
                .from(TITLE)
                .where(TITLE.KIND.eq(TitleKind.SHOW.db), TITLE.REFRESH_TIER.eq(RefreshTier.DAILY.db))
                .fetch()
        var mapped = 0
        var updated = 0
        val changed = mutableSetOf<Long>()
        shows.forEach { show ->
            val tvmazeId =
                show.value3()?.toLong() ?: show.value2()?.let { tvmaze.lookupByImdb(it) }?.id?.also {
                    dsl
                        .update(TITLE)
                        .set(TITLE.TVMAZE_ID, it.toInt())
                        .where(TITLE.ID.eq(show.value1()))
                        .execute()
                    mapped++
                }
            val episodes = tvmazeId?.let { applyDates(show.value1()!!, it) } ?: 0
            if (episodes > 0) changed += show.value1()!!
            updated += episodes
        }
        if (changed.isNotEmpty()) events.publishEvent(TitlesRefreshed(changed))
        return mapOf("shows" to shows.size, "mapped" to mapped, "episodes" to updated)
    }

    private fun applyDates(
        titleId: Long,
        tvmazeId: Long,
    ): Int {
        val airings =
            tvmaze
                .episodes(tvmazeId)
                .filter { it.number != null }
                .mapNotNull { e -> e.airing()?.let { (e.season to e.number!!) to it } }
                .toMap()
        val ours =
            dsl
                .select(EPISODE.ID, SEASON.NUMBER, EPISODE.NUMBER, EPISODE.AIR_DATE, EPISODE.AIR_INSTANT)
                .from(EPISODE)
                .join(SEASON)
                .on(SEASON.ID.eq(EPISODE.SEASON_ID))
                .where(EPISODE.TITLE_ID.eq(titleId))
                .fetch()
        val queries =
            ours.mapNotNull { e ->
                val airing = airings[e.value2()!!.toInt() to e.value3()!!.toInt()] ?: return@mapNotNull null
                val instant = airing.instant?.atOffset(ZoneOffset.UTC)
                if (airing.date == e.value4() && instant == e.value5()) return@mapNotNull null
                dsl
                    .update(EPISODE)
                    .set(EPISODE.AIR_DATE, airing.date)
                    .set(EPISODE.AIR_INSTANT, instant)
                    .set(EPISODE.AIR_DATE_TVMAZE, true)
                    .where(EPISODE.ID.eq(e.value1()))
            }
        if (queries.isNotEmpty()) dsl.batch(queries).execute()
        return queries.size
    }
}
