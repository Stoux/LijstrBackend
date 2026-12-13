package nl.lijstr.importer.site2014

import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.SCORE_HINT
import nl.lijstr.platform.jooq.Tables.SEASON_STATE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.OffsetDateTime

/** What happened to one kind of row: written, or left alone because v3 already had one. */
data class Tally2014(
    var written: Int = 0,
    var kept: Int = 0,
) {
    fun count(wrote: Boolean) {
        if (wrote) written++ else kept++
    }
}

/**
 * Writes one planned line. Existing v3 data always wins, which also makes a re-run a no-op: an answer
 * only fills a missing or empty (`none`) one, season states and hints only where there's none, the
 * review only when the person has no rating on the show at all, a show on the group list only once.
 */
class Site2014Writer(
    private val db: DSLContext,
) {
    val answers = Tally2014()
    val seasons = Tally2014()
    val reviews = Tally2014()
    val hints = Tally2014()
    val listed = Tally2014()

    /** Puts the show on the group's list; [by] is the first person with a 2014 line on it. */
    fun list(
        groupId: Long,
        titleId: Long,
        by: Long?,
        at: OffsetDateTime,
    ) = listed.count(
        db
            .insertInto(GROUP_TITLE)
            .set(GROUP_TITLE.GROUP_ID, groupId)
            .set(GROUP_TITLE.TITLE_ID, titleId)
            .set(GROUP_TITLE.ADDED_BY, by)
            .set(GROUP_TITLE.ADDED_AT, at)
            .onConflictDoNothing()
            .execute() == 1,
    )

    fun write(
        userId: Long,
        titleId: Long,
        plan: Plan2014,
        seasonIds: Map<Int, Long>,
        at: OffsetDateTime,
    ): Int {
        plan.answer?.let { answers.count(answer(userId, titleId, it, at)) }
        var missing = 0
        plan.seasons.forEach { (number, state) ->
            val seasonId = seasonIds[number]
            if (seasonId == null) missing++ else seasons.count(season(userId, seasonId, state, at))
        }
        plan.review?.let { reviews.count(review(userId, titleId, it, at)) }
        plan.hint?.let { hints.count(hint(userId, titleId, plan, at)) }
        return missing
    }

    private fun answer(
        userId: Long,
        titleId: Long,
        answer: String,
        at: OffsetDateTime,
    ): Boolean =
        db
            .insertInto(TITLE_STATE)
            .set(TITLE_STATE.USER_ID, userId)
            .set(TITLE_STATE.TITLE_ID, titleId)
            .set(TITLE_STATE.ANSWER, answer)
            .set(TITLE_STATE.ANSWERED_AT, at)
            .onConflict(TITLE_STATE.USER_ID, TITLE_STATE.TITLE_ID)
            .doUpdate()
            .set(TITLE_STATE.ANSWER, answer)
            .set(TITLE_STATE.ANSWERED_AT, at)
            // Seen and still on Wil zien doesn't go together (same rule as a title merge).
            .set(TITLE_STATE.WANT_TO_SEE, if (answer == YES) DSL.inline(false) else TITLE_STATE.WANT_TO_SEE)
            .where(TITLE_STATE.ANSWER.eq("none"))
            .execute() == 1

    private fun season(
        userId: Long,
        seasonId: Long,
        state: String,
        at: OffsetDateTime,
    ): Boolean =
        db
            .insertInto(SEASON_STATE)
            .set(SEASON_STATE.USER_ID, userId)
            .set(SEASON_STATE.SEASON_ID, seasonId)
            .set(SEASON_STATE.STATE, state)
            .set(SEASON_STATE.SET_AT, at)
            .onConflictDoNothing()
            .execute() == 1

    private fun review(
        userId: Long,
        titleId: Long,
        text: String,
        at: OffsetDateTime,
    ): Boolean {
        val rated =
            db.fetchExists(
                RATING,
                RATING.USER_ID.eq(userId),
                RATING.TITLE_ID.eq(titleId),
                RATING.SEASON_ID.isNull,
            )
        if (rated) return false
        db
            .insertInto(RATING)
            .set(RATING.USER_ID, userId)
            .set(RATING.TITLE_ID, titleId)
            .set(RATING.REVIEW, text)
            .set(RATING.CREATED_AT, at)
            .execute()
        return true
    }

    private fun hint(
        userId: Long,
        titleId: Long,
        plan: Plan2014,
        at: OffsetDateTime,
    ): Boolean =
        db
            .insertInto(SCORE_HINT)
            .set(SCORE_HINT.USER_ID, userId)
            .set(SCORE_HINT.TITLE_ID, titleId)
            .set(SCORE_HINT.SOURCE, SOURCE)
            .set(SCORE_HINT.HINT, plan.hint)
            .set(SCORE_HINT.START_SCORE, plan.startScore)
            .set(SCORE_HINT.CREATED_AT, at)
            .onConflictDoNothing()
            .execute() == 1

    companion object {
        const val SOURCE = "site_2014"
        private const val YES = "yes"
    }
}
