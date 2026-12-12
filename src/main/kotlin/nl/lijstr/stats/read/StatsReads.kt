package nl.lijstr.stats.read

import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.EPISODE_OPINION
import nl.lijstr.platform.jooq.Tables.GENRE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.SEASON_STATE
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_GENRE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.stats.calculation.EpisodeMark
import nl.lijstr.stats.calculation.Minutes
import nl.lijstr.stats.calculation.ScoreFact
import nl.lijstr.stats.calculation.SeasonStateRow
import nl.lijstr.stats.calculation.ShowRating
import nl.lijstr.stats.calculation.ShowState
import nl.lijstr.stats.calculation.TitleFacts
import nl.lijstr.stats.calculation.WatchFact
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

data class ConnectionName(
    val id: Long,
    val name: String,
    val ownerId: Long,
)

/**
 * Read-only access to other modules' tables for stats (opinions, watching, integrations). Stats
 * never writes here. Dates are Amsterdam days.
 */
@Component
class StatsReads(
    private val db: DSLContext,
) {
    fun watches(userIds: Collection<Long>): List<WatchFact> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(
                WATCH.USER_ID,
                WATCH.TITLE_ID,
                TITLE.KIND,
                WATCH.EPISODE_ID,
                WATCH.WATCHED_AT,
                WATCH.PRECISION,
                WATCH.PARTIAL,
                WATCH.WHERE_KIND,
                WATCH.WHERE_CONNECTION_ID,
                EPISODE.RUNTIME_MIN,
                TITLE.RUNTIME_MIN,
            ).from(WATCH)
            .join(TITLE)
            .on(TITLE.ID.eq(WATCH.TITLE_ID))
            .leftJoin(EPISODE)
            .on(EPISODE.ID.eq(WATCH.EPISODE_ID))
            .where(WATCH.USER_ID.`in`(userIds))
            .fetch { r ->
                val show = r[TITLE.KIND] == SHOW
                val dated = r[WATCH.PRECISION] != NONE && r[WATCH.WATCHED_AT] != null
                WatchFact(
                    userId = r[WATCH.USER_ID]!!,
                    titleId = r[WATCH.TITLE_ID]!!,
                    show = show,
                    episodeId = r[WATCH.EPISODE_ID],
                    date = if (dated) day(r[WATCH.WATCHED_AT]!!) else null,
                    minutes =
                        Minutes.of(
                            r[EPISODE.RUNTIME_MIN] ?: r[TITLE.RUNTIME_MIN],
                            show,
                            r[WATCH.PARTIAL] == true,
                        ),
                    whereKind = r[WATCH.WHERE_KIND],
                    connectionId = r[WATCH.WHERE_CONNECTION_ID],
                )
            }
    }

    /** Latest film scores, dated when given; [ScoreFact.review] = the latest version has a review. */
    fun filmScores(userIds: Collection<Long>): List<ScoreFact> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(RATING.USER_ID, RATING.TITLE_ID, RATING.SCORE, RATING.REVIEW, RATING.CREATED_AT)
            .from(RATING)
            .join(TITLE)
            .on(TITLE.ID.eq(RATING.TITLE_ID))
            .where(
                RATING.USER_ID.`in`(userIds),
                RATING.LATEST.isTrue,
                RATING.SEASON_ID.isNull,
                RATING.SCORE.isNotNull,
                TITLE.KIND.eq(MOVIE),
            ).fetch { r ->
                ScoreFact(
                    r.value1()!!,
                    r.value2()!!,
                    false,
                    r.value3()!!.toDouble(),
                    day(r.value5()!!),
                    !r.value4().isNullOrBlank(),
                )
            }
    }

    fun showRatings(userIds: Collection<Long>): List<ShowRating> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(RATING.USER_ID, RATING.TITLE_ID, SEASON.NUMBER, RATING.SCORE, RATING.REVIEW, RATING.CREATED_AT)
            .from(RATING)
            .join(TITLE)
            .on(TITLE.ID.eq(RATING.TITLE_ID))
            .leftJoin(SEASON)
            .on(SEASON.ID.eq(RATING.SEASON_ID))
            .where(RATING.USER_ID.`in`(userIds), RATING.LATEST.isTrue, TITLE.KIND.eq(SHOW))
            .fetch { r ->
                ShowRating(
                    r.value1()!!,
                    r.value2()!!,
                    r.value3()?.toInt(),
                    r.value4()?.toDouble(),
                    !r.value5().isNullOrBlank(),
                    day(r.value6()!!),
                )
            }
    }

    fun episodeMarks(userIds: Collection<Long>): List<EpisodeMark> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(
                EPISODE_OPINION.USER_ID,
                EPISODE.TITLE_ID,
                EPISODE_OPINION.EPISODE_ID,
                EPISODE_OPINION.SCORE,
                EPISODE_OPINION.THUMB,
                EPISODE_OPINION.UPDATED_AT,
            ).from(EPISODE_OPINION)
            .join(EPISODE)
            .on(EPISODE.ID.eq(EPISODE_OPINION.EPISODE_ID))
            .where(EPISODE_OPINION.USER_ID.`in`(userIds))
            .fetch { r ->
                EpisodeMark(
                    r.value1()!!,
                    r.value2()!!,
                    r.value3()!!,
                    r.value4()?.toDouble(),
                    r.value5()?.toInt(),
                    day(r.value6()!!),
                )
            }
    }

    fun seasonStates(userIds: Collection<Long>): List<SeasonStateRow> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(
                SEASON_STATE.USER_ID,
                SEASON.TITLE_ID,
                SEASON.NUMBER,
                SEASON_STATE.STATE,
                SEASON_STATE.UPTO_EPISODE,
                SEASON_STATE.SET_AT,
            ).from(SEASON_STATE)
            .join(SEASON)
            .on(SEASON.ID.eq(SEASON_STATE.SEASON_ID))
            .where(SEASON_STATE.USER_ID.`in`(userIds))
            .fetch { r ->
                SeasonStateRow(
                    r.value1()!!,
                    r.value2()!!,
                    r.value3()!!.toInt(),
                    r.value4()!!,
                    r.value5()?.toInt(),
                    day(r.value6()!!),
                )
            }
    }

    /** Show status and specials toggle per person per show they have a state for. */
    fun showStates(userIds: Collection<Long>): List<ShowState> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(
                TITLE_STATE.USER_ID,
                TITLE_STATE.TITLE_ID,
                TITLE_STATE.SHOW_STATUS,
                TITLE_STATE.INCLUDE_SPECIALS,
                TITLE_STATE.UPDATED_AT,
            ).from(TITLE_STATE)
            .join(TITLE)
            .on(TITLE.ID.eq(TITLE_STATE.TITLE_ID))
            .where(TITLE_STATE.USER_ID.`in`(userIds), TITLE.KIND.eq(SHOW))
            .fetch { r -> ShowState(r.value1()!!, r.value2()!!, r.value3(), r.value4(), day(r.value5()!!)) }
    }

    /** Whether a show is still running (its next episodes count as not aired yet). */
    fun running(showIds: Collection<Long>): Map<Long, Boolean> =
        if (showIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(TITLE.ID, TITLE.STATUS)
                .from(TITLE)
                .where(TITLE.ID.`in`(showIds))
                .fetchMap({ it.value1()!! }, { it.value2() == RETURNING })
        }

    /** Distinct titles each person wrote a review for in [year] (any version). */
    fun reviewsIn(
        userIds: Collection<Long>,
        year: Int,
    ): Map<Long, Int> {
        if (userIds.isEmpty()) return emptyMap()
        val from = LocalDate.of(year, 1, 1).atStartOfDay(AMSTERDAM).toOffsetDateTime()
        val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(AMSTERDAM).toOffsetDateTime()
        return db
            .select(RATING.USER_ID, DSL.countDistinct(RATING.TITLE_ID, RATING.SEASON_ID))
            .from(RATING)
            .where(
                RATING.USER_ID.`in`(userIds),
                RATING.REVIEW.isNotNull,
                RATING.REVIEW.ne(""),
                RATING.CREATED_AT.ge(from),
                RATING.CREATED_AT.lt(to),
            ).groupBy(RATING.USER_ID)
            .fetchMap({ it.value1()!! }, { it.value2() })
    }

    /** Genres, IMDb and year per title: the lean part of the catalog the blocks need. */
    fun titleFacts(ids: Collection<Long>): Map<Long, TitleFacts> {
        if (ids.isEmpty()) return emptyMap()
        val genres =
            db
                .select(TITLE_GENRE.TITLE_ID, TITLE_GENRE.GENRE_ID)
                .from(TITLE_GENRE)
                .where(TITLE_GENRE.TITLE_ID.`in`(ids))
                .orderBy(TITLE_GENRE.TITLE_ID, TITLE_GENRE.GENRE_ID)
                .fetch()
                .groupBy({ it.value1()!! }, { it.value2()!! })
        return db
            .select(TITLE.ID, TITLE.IMDB_RATING, TITLE.YEAR)
            .from(TITLE)
            .where(TITLE.ID.`in`(ids))
            .fetch()
            .associate {
                it.value1()!! to
                    TitleFacts(genres[it.value1()].orEmpty(), it.value2()?.toDouble(), it.value3()?.toInt())
            }
    }

    fun genreNames(): Map<Int, String> =
        db.select(GENRE.ID, GENRE.NAME_NL).from(GENRE).fetchMap({
            it.value1()!!
        }, { it.value2()!! })

    /** Active people with a score given or a dated watch in [year]. */
    fun activeIn(year: Int): List<Long> {
        val from = LocalDate.of(year, 1, 1).atStartOfDay(AMSTERDAM).toOffsetDateTime()
        val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(AMSTERDAM).toOffsetDateTime()
        val scored = DSL.select(RATING.USER_ID).from(RATING).where(RATING.CREATED_AT.ge(from), RATING.CREATED_AT.lt(to))
        val watched =
            DSL
                .select(
                    WATCH.USER_ID,
                ).from(WATCH)
                .where(WATCH.WATCHED_AT.ge(from), WATCH.WATCHED_AT.lt(to), WATCH.PRECISION.ne(NONE))
        return db
            .select(APP_USER.ID)
            .from(APP_USER)
            .where(APP_USER.DEACTIVATED_AT.isNull, APP_USER.ID.`in`(scored).or(APP_USER.ID.`in`(watched)))
            .orderBy(APP_USER.ID)
            .fetch(APP_USER.ID)
            .filterNotNull()
    }

    fun connections(ids: Collection<Long>): Map<Long, ConnectionName> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(CONNECTION.ID, CONNECTION.NAME, CONNECTION.OWNER_ID)
                .from(CONNECTION)
                .where(CONNECTION.ID.`in`(ids))
                .fetch { ConnectionName(it.value1()!!, it.value2()!!, it.value3()!!) }
                .associateBy { it.id }
        }

    companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
        private const val SHOW = "show"
        private const val MOVIE = "movie"
        private const val NONE = "none"
        private const val RETURNING = "returning"

        fun day(at: OffsetDateTime): LocalDate = at.atZoneSameInstant(AMSTERDAM).toLocalDate()
    }
}
