package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.catalog.external.imdb.ImdbDatasets
import nl.lijstr.catalog.external.imdb.ImdbRating
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.jooq.Query
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Daily IMDb datasets: episode IMDb ids from `title.episode` (TMDB doesn't give them per season),
 * then ratings and votes from `title.ratings` for titles and episodes. A rating that moves by 0.1 or
 * more (or appears) also goes to `score_history`.
 */
@Component
class ImdbRatingsJob(
    private val dsl: DSLContext,
    private val datasets: ImdbDatasets,
    private val events: ApplicationEventPublisher,
) {
    fun run(): Map<String, Any> {
        val episodeIds = matchEpisodes()
        val (titles, episodes, history) = updateRatings()
        return mapOf("episodeIds" to episodeIds, "titles" to titles, "episodes" to episodes, "history" to history)
    }

    /** Fills or corrects `episode.imdb_id` by show, season and number. */
    private fun matchEpisodes(): Int {
        val shows =
            dsl
                .select(TITLE.IMDB_ID, TITLE.ID)
                .from(TITLE)
                .where(TITLE.KIND.eq(TitleKind.SHOW.db), TITLE.IMDB_ID.isNotNull)
                .fetchMap(TITLE.IMDB_ID, TITLE.ID)
        if (shows.isEmpty()) return 0
        val found = mutableMapOf<Triple<Long, Int, Int>, String>()
        datasets.episodes(shows.keys) { e ->
            if (e.season != null &&
                e.episode != null
            ) {
                found[Triple(shows.getValue(e.showImdbId), e.season, e.episode)] = e.imdbId
            }
        }
        val updates =
            dsl
                .select(EPISODE.ID, EPISODE.TITLE_ID, SEASON.NUMBER, EPISODE.NUMBER, EPISODE.IMDB_ID)
                .from(EPISODE)
                .join(SEASON)
                .on(SEASON.ID.eq(EPISODE.SEASON_ID))
                .where(EPISODE.TITLE_ID.`in`(shows.values))
                .fetch()
                .mapNotNull { r ->
                    val imdb = found[Triple(r.value2()!!, r.value3()!!.toInt(), r.value4()!!.toInt())]
                    if (imdb == null ||
                        imdb == r.value5()
                    ) {
                        null
                    } else {
                        dsl.update(EPISODE).set(EPISODE.IMDB_ID, imdb).where(EPISODE.ID.eq(r.value1()))
                    }
                }
        execute(updates)
        return updates.size
    }

    private fun updateRatings(): Triple<Int, Int, Int> {
        val titles =
            dsl
                .select(TITLE.IMDB_ID, TITLE.ID, TITLE.IMDB_RATING, TITLE.IMDB_VOTES)
                .from(TITLE)
                .where(TITLE.IMDB_ID.isNotNull)
                .fetch()
                .associate { it.value1()!! to Known(it.value2()!!, null, it.value3(), it.value4()) }
        val episodes =
            dsl
                .select(EPISODE.IMDB_ID, EPISODE.TITLE_ID, EPISODE.ID, EPISODE.IMDB_RATING, EPISODE.IMDB_VOTES)
                .from(EPISODE)
                .where(EPISODE.IMDB_ID.isNotNull)
                .fetch()
                .associate { it.value1()!! to Known(it.value2()!!, it.value3(), it.value4(), it.value5()) }
        val queries = mutableListOf<Query>()
        var titleCount = 0
        var episodeCount = 0
        var historyCount = 0
        val changed = mutableSetOf<Long>()
        datasets.ratings { r ->
            val known = titles[r.imdbId] ?: episodes[r.imdbId] ?: return@ratings
            if (known.rating?.compareTo(r.rating) == 0 && known.votes == r.votes) return@ratings
            queries += update(known, r)
            changed += known.titleId
            if (known.episodeId == null) titleCount++ else episodeCount++
            if (known.rating == null || (known.rating - r.rating).abs() >= MOVE) {
                queries += history(known, r.rating)
                historyCount++
            }
        }
        execute(queries)
        if (changed.isNotEmpty()) events.publishEvent(TitlesRefreshed(changed))
        return Triple(titleCount, episodeCount, historyCount)
    }

    private fun update(
        known: Known,
        r: ImdbRating,
    ): Query =
        if (known.episodeId == null) {
            dsl
                .update(
                    TITLE,
                ).set(TITLE.IMDB_RATING, r.rating)
                .set(TITLE.IMDB_VOTES, r.votes)
                .where(TITLE.ID.eq(known.titleId))
        } else {
            dsl
                .update(
                    EPISODE,
                ).set(EPISODE.IMDB_RATING, r.rating)
                .set(EPISODE.IMDB_VOTES, r.votes)
                .where(EPISODE.ID.eq(known.episodeId))
        }

    private fun history(
        known: Known,
        value: BigDecimal,
    ): Query =
        dsl
            .insertInto(SCORE_HISTORY)
            .set(SCORE_HISTORY.TITLE_ID, known.titleId)
            .set(SCORE_HISTORY.EPISODE_ID, known.episodeId)
            .set(SCORE_HISTORY.SOURCE, "imdb")
            .set(SCORE_HISTORY.VALUE, value)

    private fun execute(queries: List<Query>) {
        queries.chunked(BATCH).forEach { dsl.batch(it).execute() }
    }

    private data class Known(
        val titleId: Long,
        val episodeId: Long?,
        val rating: BigDecimal?,
        val votes: Int?,
    )

    private companion object {
        val MOVE = BigDecimal("0.1")
        const val BATCH = 500
    }
}
