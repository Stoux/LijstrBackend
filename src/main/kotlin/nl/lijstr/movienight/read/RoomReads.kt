package nl.lijstr.movienight.read

import nl.lijstr.movienight.calculation.RoomScore
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import org.jooq.DSLContext
import org.springframework.stereotype.Component

/**
 * Read-only view on opinions and watching for the deck and Samen kijken: Wil zien, seen and film
 * scores. Films only. Never writes.
 */
@Component
class RoomReads(
    private val db: DSLContext,
) {
    /** Latest film scores with the title's IMDb rating, for Verwacht. */
    fun filmScores(userIds: Collection<Long>): List<RoomScore> {
        if (userIds.isEmpty()) return emptyList()
        return db
            .select(RATING.USER_ID, RATING.TITLE_ID, RATING.SCORE, TITLE.IMDB_RATING)
            .from(RATING)
            .join(TITLE)
            .on(TITLE.ID.eq(RATING.TITLE_ID))
            .where(
                RATING.USER_ID.`in`(userIds),
                RATING.LATEST.isTrue,
                RATING.SEASON_ID.isNull,
                RATING.SCORE.isNotNull,
                TITLE.KIND.eq(MOVIE),
            ).fetch { RoomScore(it.value1()!!, it.value2()!!, it.value3()!!.toDouble(), it.value4()?.toDouble()) }
    }

    /** Per film, who of [userIds] has it on Wil zien. */
    fun wants(userIds: Collection<Long>): Map<Long, Set<Long>> {
        if (userIds.isEmpty()) return emptyMap()
        return db
            .select(TITLE_STATE.TITLE_ID, TITLE_STATE.USER_ID)
            .from(TITLE_STATE)
            .join(TITLE)
            .on(TITLE.ID.eq(TITLE_STATE.TITLE_ID))
            .where(TITLE_STATE.USER_ID.`in`(userIds), TITLE_STATE.WANT_TO_SEE.isTrue, TITLE.KIND.eq(MOVIE))
            .fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! })
            .mapValues { it.value.toSet() }
    }

    /** Per title, who of [userIds] saw it: answered yes, scored it or logged a watch. */
    fun seen(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Long, Set<Long>> {
        if (userIds.isEmpty() || titleIds.isEmpty()) return emptyMap()
        val answered =
            db
                .select(TITLE_STATE.TITLE_ID, TITLE_STATE.USER_ID)
                .from(TITLE_STATE)
                .where(
                    TITLE_STATE.USER_ID.`in`(userIds),
                    TITLE_STATE.TITLE_ID.`in`(titleIds),
                    TITLE_STATE.ANSWER.eq("yes"),
                )
        val scored =
            db
                .select(RATING.TITLE_ID, RATING.USER_ID)
                .from(RATING)
                .where(RATING.USER_ID.`in`(userIds), RATING.TITLE_ID.`in`(titleIds), RATING.LATEST.isTrue)
        val watched =
            db
                .select(WATCH.TITLE_ID, WATCH.USER_ID)
                .from(WATCH)
                .where(WATCH.USER_ID.`in`(userIds), WATCH.TITLE_ID.`in`(titleIds))
        return answered
            .union(scored)
            .union(watched)
            .fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! })
            .mapValues { it.value.toSet() }
    }

    private companion object {
        const val MOVIE = "movie"
    }
}
