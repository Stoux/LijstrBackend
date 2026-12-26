package nl.lijstr.opinions.write

import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.platform.jooq.tables.records.TitleStateRecord
import org.jooq.Condition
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

/** A user's title state and every rating version on the title (seasons too), to put back on undo. */
data class OpinionRows(
    val state: TitleStateRecord?,
    val ratings: List<RatingRecord>,
)

/** The version a save ended up in; [fresh] = a new one rather than an edit in place. */
data class SavedRating(
    val record: RatingRecord,
    val fresh: Boolean,
    /** The version a fresh one took over from. */
    val replaces: Long? = null,
)

/** `title_state` + `rating` rows; [seasonId] null = the title itself, else a season of a show. */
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
        seasonId: Long? = null,
    ): RatingRecord? = ratings(userId, titleId, seasonId).firstOrNull { it.latest }

    /** Older answers without a score or review (from the old Lijstr), per user, as "Eerder" entries. */
    fun answerVersions(
        titleId: Long,
        userIds: Collection<Long>,
    ): Map<Long, List<RatingVersion>> =
        db
            .selectFrom(ANSWER_VERSION)
            .where(ANSWER_VERSION.TITLE_ID.eq(titleId), ANSWER_VERSION.USER_ID.`in`(userIds))
            .fetch()
            .groupBy({ it.userId }) {
                RatingVersion(it.id, null, null, it.createdAt, it.supersededAt, Answer.of(it.answer))
            }

    /** Newest first. */
    fun ratings(
        userId: Long,
        titleId: Long,
        seasonId: Long? = null,
    ): List<RatingRecord> =
        db
            .selectFrom(RATING)
            .where(RATING.USER_ID.eq(userId), RATING.TITLE_ID.eq(titleId), season(seasonId))
            .orderBy(RATING.CREATED_AT.desc(), RATING.ID.desc())
            .fetch()

    fun newVersion(
        userId: Long,
        titleId: Long,
        input: RatingInput,
        now: OffsetDateTime,
        seasonId: Long? = null,
    ): SavedRating {
        val before = latest(userId, titleId, seasonId)
        before?.apply {
            latest = false
            supersededAt = now
            store()
        }
        val record =
            db.newRecord(RATING).apply {
                this.userId = userId
                this.titleId = titleId
                this.seasonId = seasonId
                apply(input)
                latest = true
                createdAt = now
                store()
            }
        return SavedRating(record, fresh = true, replaces = before?.id)
    }

    /** Fixes the current version in place (same viewing, marked "bewerkt"); creates one when there's none. */
    fun editLatest(
        userId: Long,
        titleId: Long,
        input: RatingInput,
        now: OffsetDateTime,
        seasonId: Long? = null,
    ): SavedRating {
        val latest = latest(userId, titleId, seasonId) ?: return newVersion(userId, titleId, input, now, seasonId)
        latest.apply(input)
        latest.editedAt = now
        latest.store()
        return SavedRating(latest, fresh = false)
    }

    fun deleteLatest(
        userId: Long,
        titleId: Long,
        seasonId: Long? = null,
    ) {
        latest(userId, titleId, seasonId)?.delete()
    }

    fun snapshot(
        userId: Long,
        titleId: Long,
    ) = OpinionRows(state(userId, titleId)?.copyWithKey(), allRatings(userId, titleId).map { db.newRecord(RATING, it) })

    /** Back to [rows]: ratings added since go, changed ones get their old values, the state too. */
    fun restore(
        userId: Long,
        titleId: Long,
        rows: OpinionRows,
    ) {
        val keep = rows.ratings.map { it.id }.toSet()
        allRatings(userId, titleId).filter { it.id !in keep }.forEach { it.delete() }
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

    private fun allRatings(
        userId: Long,
        titleId: Long,
    ): List<RatingRecord> = db.selectFrom(RATING).where(RATING.USER_ID.eq(userId), RATING.TITLE_ID.eq(titleId)).fetch()

    private fun season(seasonId: Long?): Condition =
        if (seasonId ==
            null
        ) {
            RATING.SEASON_ID.isNull
        } else {
            RATING.SEASON_ID.eq(seasonId)
        }

    private fun TitleStateRecord.copyWithKey(): TitleStateRecord = db.newRecord(TITLE_STATE, this)

    private fun RatingRecord.apply(input: RatingInput) {
        score = input.score?.let(BigDecimal::valueOf)
        review = input.review?.takeIf { it.isNotBlank() }
        reviewSpoiler = input.spoiler
        visibility = input.visibility
    }
}
