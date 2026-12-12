package nl.lijstr.opinions.write

import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.platform.jooq.tables.records.TitleStateRecord
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.OffsetDateTime

data class RatingInput(
    val score: Double?,
    val review: String?,
    val spoiler: Boolean,
    val visibility: String,
)

/** A user's title state and title-level rating versions at one moment, to put back on undo. */
data class OpinionRows(
    val state: TitleStateRecord?,
    val ratings: List<RatingRecord>,
)

/** `title_state` + title-level `rating` rows (season ratings come with shows). */
@Repository
class OpinionStore(
    private val db: DSLContext,
) {
    fun state(
        userId: Long,
        titleId: Long,
    ): TitleStateRecord? =
        db.selectFrom(TITLE_STATE).where(TITLE_STATE.USER_ID.eq(userId), TITLE_STATE.TITLE_ID.eq(titleId)).fetchOne()

    /** The row to change; created (not yet stored) when the user never touched the title. */
    fun stateForUpdate(
        userId: Long,
        titleId: Long,
    ): TitleStateRecord =
        state(userId, titleId) ?: db.newRecord(TITLE_STATE).apply {
            this.userId = userId
            this.titleId = titleId
            answer = Answer.NONE.code
            wantToSee = false
            noScoreOk = false
        }

    fun latest(
        userId: Long,
        titleId: Long,
    ): RatingRecord? = ratings(userId, titleId).firstOrNull { it.latest }

    /** Newest first. */
    fun ratings(
        userId: Long,
        titleId: Long,
    ): List<RatingRecord> =
        db
            .selectFrom(RATING)
            .where(RATING.USER_ID.eq(userId), RATING.TITLE_ID.eq(titleId), RATING.SEASON_ID.isNull)
            .orderBy(RATING.CREATED_AT.desc(), RATING.ID.desc())
            .fetch()

    fun newVersion(
        userId: Long,
        titleId: Long,
        input: RatingInput,
        now: OffsetDateTime,
    ) {
        latest(userId, titleId)?.let {
            it.latest = false
            it.supersededAt = now
            it.store()
        }
        db.newRecord(RATING).apply {
            this.userId = userId
            this.titleId = titleId
            apply(input)
            latest = true
            createdAt = now
            store()
        }
    }

    /** Fixes the current version in place (same viewing); creates one when there's none. */
    fun editLatest(
        userId: Long,
        titleId: Long,
        input: RatingInput,
        now: OffsetDateTime,
    ) {
        val latest = latest(userId, titleId) ?: return newVersion(userId, titleId, input, now)
        latest.apply(input)
        latest.store()
    }

    fun deleteLatest(
        userId: Long,
        titleId: Long,
    ) {
        latest(userId, titleId)?.delete()
    }

    fun snapshot(
        userId: Long,
        titleId: Long,
    ) = OpinionRows(state(userId, titleId)?.copyWithKey(), ratings(userId, titleId).map { db.newRecord(RATING, it) })

    /** Back to [rows]: ratings added since go, changed ones get their old values, the state too. */
    fun restore(
        userId: Long,
        titleId: Long,
        rows: OpinionRows,
    ) {
        val keep = rows.ratings.map { it.id }.toSet()
        ratings(userId, titleId).filter { it.id !in keep }.forEach { it.delete() }
        rows.ratings.forEach {
            db
                .insertInto(RATING)
                .set(it)
                .onConflict(RATING.ID)
                .doUpdate()
                .set(it)
                .execute()
        }
        db.deleteFrom(TITLE_STATE).where(TITLE_STATE.USER_ID.eq(userId), TITLE_STATE.TITLE_ID.eq(titleId)).execute()
        rows.state?.let { db.insertInto(TITLE_STATE).set(it).execute() }
    }

    private fun TitleStateRecord.copyWithKey(): TitleStateRecord = db.newRecord(TITLE_STATE, this)

    private fun RatingRecord.apply(input: RatingInput) {
        score = input.score?.let(BigDecimal::valueOf)
        review = input.review?.takeIf { it.isNotBlank() }
        reviewSpoiler = input.spoiler
        visibility = input.visibility
    }
}
