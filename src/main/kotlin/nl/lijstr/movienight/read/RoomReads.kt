package nl.lijstr.movienight.read

import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component

/**
 * Read-only view on opinions and watching for the deck and Samen kijken: Wil zien, seen and the
 * group's mean scores. Films only. Never writes. Verwacht comes from `opinions.Expectations`.
 */
@Component
class RoomReads(
    private val db: DSLContext,
) {
    /** Per title, the mean latest score of [userIds], for the "good" seen rule. */
    fun means(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Long, Double> {
        if (userIds.isEmpty() || titleIds.isEmpty()) return emptyMap()
        return db
            .select(RATING.TITLE_ID, DSL.avg(RATING.SCORE))
            .from(RATING)
            .where(
                RATING.USER_ID.`in`(userIds),
                RATING.TITLE_ID.`in`(titleIds),
                RATING.LATEST.isTrue,
                RATING.SEASON_ID.isNull,
                RATING.SCORE.isNotNull,
            ).groupBy(RATING.TITLE_ID)
            .fetchMap({ it.value1()!! }, { it.value2()!!.toDouble() })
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
