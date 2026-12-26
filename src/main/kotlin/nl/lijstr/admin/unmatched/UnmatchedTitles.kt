package nl.lijstr.admin.unmatched

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.TitleKind
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.LIST_ITEM
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.tables.records.UnmatchedTitleRecord
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import tools.jackson.databind.DeserializationFeature
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** What an admin pick attached; users who already had an opinion on the picked title keep theirs. */
data class Attached(
    val states: Int,
    val ratings: Int,
    val watches: Int,
    val comments: Int,
    val listItems: Int,
    val keptExisting: Int,
)

/**
 * The import fix list: old movies without a TMDB match. Picking the TMDB title pulls it into the
 * catalog and attaches the opinions that waited in `pending`, on the old group list.
 */
@Service
class UnmatchedTitles(
    private val dsl: DSLContext,
    private val sync: CatalogSync,
) {
    private val json = jacksonMapperBuilder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build()

    fun list(): List<UnmatchedTitleRecord> =
        dsl
            .selectFrom(
                UNMATCHED_TITLE,
            ).orderBy(UNMATCHED_TITLE.RESOLVED_AT.asc().nullsFirst(), UNMATCHED_TITLE.ID)
            .fetch()

    /** The queue ("23 te gaan"): unpicked and not thrown away, skipped ones last. */
    fun open(): List<UnmatchedTitleRecord> =
        dsl
            .selectFrom(UNMATCHED_TITLE)
            .where(UNMATCHED_TITLE.RESOLVED_TITLE_ID.isNull, UNMATCHED_TITLE.DISCARDED.isFalse)
            .orderBy(UNMATCHED_TITLE.SKIPPED, UNMATCHED_TITLE.ID)
            .fetch()

    /** "Geen film, weggooien": the waiting opinions go, the row stays. Returns what was waiting, for undo. */
    fun discard(id: Long): Pair<UnmatchedTitleRecord, JSONB?> {
        val row = find(id)
        if (row.resolvedTitleId != null || row.discarded == true) throw ApiException(ErrorCode.CONFLICT)
        dsl
            .update(UNMATCHED_TITLE)
            .set(UNMATCHED_TITLE.DISCARDED, true)
            .set(UNMATCHED_TITLE.SKIPPED, false)
            .set(UNMATCHED_TITLE.PENDING, null as JSONB?)
            .where(UNMATCHED_TITLE.ID.eq(id))
            .execute()
        return find(id) to row.pending
    }

    /** Back on the queue with what was waiting. */
    fun restore(
        id: Long,
        pending: String?,
    ) {
        val row = find(id)
        if (row.discarded != true) throw ApiException(ErrorCode.CONFLICT)
        dsl
            .update(UNMATCHED_TITLE)
            .set(UNMATCHED_TITLE.DISCARDED, false)
            .set(UNMATCHED_TITLE.PENDING, pending?.let(JSONB::valueOf))
            .where(UNMATCHED_TITLE.ID.eq(id))
            .execute()
    }

    fun pending(row: UnmatchedTitleRecord): PendingOpinions =
        row.pending?.let { json.readValue<PendingOpinions>(it.data()) } ?: PendingOpinions()

    fun candidates(row: UnmatchedTitleRecord): List<Candidate> =
        row.candidates?.let { json.readValue<List<Candidate>>(it.data()) }.orEmpty()

    fun resolve(
        id: Long,
        tmdbId: Long,
        adminId: Long,
    ): Pair<UnmatchedTitleRecord, Attached?> {
        val row = find(id)
        val titleId = sync.ensureTitle(TitleKind.MOVIE, tmdbId)
        if (row.resolvedTitleId != null) {
            // Picking the same title again is a no-op; another title would need the opinions moved.
            if (row.resolvedTitleId == titleId) return row to null
            throw ApiException(ErrorCode.BAD_REQUEST)
        }
        val attached =
            dsl.transactionResult { tx ->
                val db = tx.dsl()
                val result = attach(db, titleId, pending(row), now())
                db
                    .update(UNMATCHED_TITLE)
                    .set(UNMATCHED_TITLE.RESOLVED_TITLE_ID, titleId)
                    .set(UNMATCHED_TITLE.RESOLVED_BY, adminId)
                    .set(UNMATCHED_TITLE.RESOLVED_AT, now())
                    .set(UNMATCHED_TITLE.PENDING, null as JSONB?)
                    .set(UNMATCHED_TITLE.SKIPPED, false)
                    .where(UNMATCHED_TITLE.ID.eq(id))
                    .execute()
                result
            }
        return find(id) to attached
    }

    /** "Overslaan": stays on the list, out of the queue. */
    fun skip(
        id: Long,
        skipped: Boolean,
    ): UnmatchedTitleRecord {
        find(id)
        dsl
            .update(UNMATCHED_TITLE)
            .set(UNMATCHED_TITLE.SKIPPED, skipped)
            .where(UNMATCHED_TITLE.ID.eq(id))
            .execute()
        return find(id)
    }

    private fun attach(
        db: DSLContext,
        titleId: Long,
        p: PendingOpinions,
        now: OffsetDateTime,
    ): Attached {
        val existing =
            db
                .select(TITLE_STATE.USER_ID)
                .from(TITLE_STATE)
                .where(TITLE_STATE.TITLE_ID.eq(titleId))
                .fetchSet(TITLE_STATE.USER_ID)
        p.groupTitle?.let { addToLegacyList(db, titleId, it, now) }
        val states = p.states.filter { it.userId !in existing }
        val ratings = p.ratings.filter { it.userId !in existing }
        val answers = p.answers.filter { it.userId !in existing }
        val watches = p.watches.filter { it.userId !in existing }
        states.forEach {
            db
                .insertInto(TITLE_STATE)
                .set(TITLE_STATE.USER_ID, it.userId)
                .set(TITLE_STATE.TITLE_ID, titleId)
                .set(TITLE_STATE.ANSWER, it.answer)
                .set(TITLE_STATE.WANT_TO_SEE, it.wantToSee)
                .set(TITLE_STATE.ANSWERED_AT, it.answeredAt)
                .set(TITLE_STATE.UPDATED_AT, it.updatedAt ?: now)
                .execute()
        }
        ratings.forEach {
            db
                .insertInto(RATING)
                .set(RATING.USER_ID, it.userId)
                .set(RATING.TITLE_ID, titleId)
                .set(RATING.SCORE, it.score)
                .set(RATING.REVIEW, it.review)
                .set(RATING.VISIBILITY, MEMBERS)
                .set(RATING.LATEST, it.latest)
                .set(RATING.CREATED_AT, it.createdAt ?: now)
                .set(RATING.SUPERSEDED_AT, it.supersededAt)
                .execute()
        }
        answers.forEach {
            db
                .insertInto(ANSWER_VERSION)
                .set(ANSWER_VERSION.USER_ID, it.userId)
                .set(ANSWER_VERSION.TITLE_ID, titleId)
                .set(ANSWER_VERSION.ANSWER, it.answer)
                .set(ANSWER_VERSION.CREATED_AT, it.createdAt ?: now)
                .set(ANSWER_VERSION.SUPERSEDED_AT, it.supersededAt)
                .execute()
        }
        watches.forEach {
            db
                .insertInto(WATCH)
                .set(WATCH.USER_ID, it.userId)
                .set(WATCH.TITLE_ID, titleId)
                .set(WATCH.PRECISION, "none")
                .set(WATCH.SOURCE, IMPORT_SOURCE)
                .set(WATCH.CREATED_AT, it.createdAt ?: now)
                .execute()
        }
        attachRest(db, titleId, p, now)
        val keptExisting = p.states.count { it.userId in existing }
        return Attached(states.size, ratings.size, watches.size, p.comments.size, p.listIds.size, keptExisting)
    }

    private fun addToLegacyList(
        db: DSLContext,
        titleId: Long,
        added: PendingGroupTitle,
        now: OffsetDateTime,
    ) {
        val group =
            db
                .select(
                    USER_GROUP.ID,
                ).from(USER_GROUP)
                .where(USER_GROUP.SLUG.eq(LEGACY_GROUP_SLUG))
                .fetchOne(USER_GROUP.ID)
        if (group == null) return
        db
            .insertInto(GROUP_TITLE)
            .set(GROUP_TITLE.GROUP_ID, group)
            .set(GROUP_TITLE.TITLE_ID, titleId)
            .set(GROUP_TITLE.ADDED_BY, added.addedBy)
            .set(GROUP_TITLE.ADDED_AT, added.addedAt ?: now)
            .onConflictDoNothing()
            .execute()
    }

    private fun attachRest(
        db: DSLContext,
        titleId: Long,
        p: PendingOpinions,
        now: OffsetDateTime,
    ) {
        p.comments.forEach {
            db
                .insertInto(COMMENT)
                .set(COMMENT.AUTHOR_ID, it.authorId)
                .set(COMMENT.TITLE_ID, titleId)
                .set(COMMENT.BODY_MD, it.body)
                .set(COMMENT.VISIBILITY, MEMBERS)
                .set(COMMENT.CREATED_AT, it.createdAt ?: now)
                .execute()
        }
        p.listIds.forEach { listId ->
            val position =
                db
                    .select(
                        DSL.coalesce(DSL.max(LIST_ITEM.POSITION), 0),
                    ).from(LIST_ITEM)
                    .where(LIST_ITEM.LIST_ID.eq(listId))
                    .fetchSingle()
                    .value1()
            db
                .insertInto(LIST_ITEM)
                .set(LIST_ITEM.LIST_ID, listId)
                .set(LIST_ITEM.TITLE_ID, titleId)
                .set(LIST_ITEM.POSITION, position + 1)
                .set(LIST_ITEM.ADDED_AT, now)
                .onConflictDoNothing()
                .execute()
        }
        p.fieldHistory.forEach {
            db
                .insertInto(FIELD_HISTORY)
                .set(FIELD_HISTORY.TITLE_ID, titleId)
                .set(FIELD_HISTORY.FIELD, it.field)
                .set(FIELD_HISTORY.OLD_VALUE, it.oldValue)
                .set(FIELD_HISTORY.NEW_VALUE, it.newValue)
                .set(FIELD_HISTORY.AT, it.at ?: now)
                .set(FIELD_HISTORY.SOURCE, IMPORT_SOURCE)
                .execute()
        }
    }

    private fun find(id: Long): UnmatchedTitleRecord =
        dsl.selectFrom(UNMATCHED_TITLE).where(UNMATCHED_TITLE.ID.eq(id)).fetchOne()
            ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun now() = OffsetDateTime.now(ZoneOffset.UTC)

    data class Candidate(
        val tmdbId: Long,
        val title: String,
        val year: Int? = null,
    )

    private companion object {
        const val LEGACY_GROUP_SLUG = "de-lijstr-og"
        const val MEMBERS = "members"
        const val IMPORT_SOURCE = "import_lijstr"
    }
}
