package nl.lijstr.importer

import nl.lijstr.platform.jooq.Tables.ACTIVITY
import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.GROUP_MEMBER
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.LIST
import nl.lijstr.platform.jooq.Tables.LIST_ITEM
import nl.lijstr.platform.jooq.Tables.MEME_IMAGE
import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.Tables.USER_PERMISSION
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.tables.records.UnmatchedTitleRecord
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.Table
import org.jooq.impl.DSL
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Writes an [ImportPlan] into Postgres. User data is truncated and written whole every run (also how
 * cutover works); the catalog is kept. Runs as one transaction, so a failed run leaves the old state.
 */
class ImportStore(
    private val dsl: DSLContext,
    private val json: (Any) -> String,
) {
    // Postgres keeps microseconds; the activity step finds the undated rows by this exact value.
    private val now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)

    /** Unmatched movies an admin already resolved: a re-run attaches their opinions and keeps the row. */
    fun resolutions(): List<UnmatchedTitleRecord> =
        dsl.selectFrom(UNMATCHED_TITLE).where(UNMATCHED_TITLE.RESOLVED_TITLE_ID.isNotNull).fetch()

    fun write(
        plan: ImportPlan,
        titles: Map<Long, Long>,
        unmatched: List<UnmatchedMovie>,
        resolutions: List<UnmatchedTitleRecord> = emptyList(),
    ) {
        dsl.transaction { tx ->
            val db = tx.dsl()
            // Cascade takes every table that points at a user or group with it; the catalog has no such links.
            db.truncate(APP_USER, USER_GROUP, MEME_QUOTE, MEME_IMAGE, UNMATCHED_TITLE).cascade().execute()
            db.deleteFrom(FIELD_HISTORY).where(FIELD_HISTORY.SOURCE.eq(SOURCE)).execute()
            writeUsers(db, plan)
            resolutions.forEach { resolved ->
                db.newRecord(UNMATCHED_TITLE, resolved).apply { pending = null }.insert()
            }
            val groupId = writeGroup(db, plan, titles)
            writeOpinions(db, plan, titles)
            writeWatchesAndComments(db, plan, titles)
            writeLists(db, plan, titles, groupId)
            writeRest(db, plan, titles)
            writeActivity(db, groupId)
            writeUnmatched(db, PendingOpinions.split(plan, unmatched.map { it.movieId }.toSet()), unmatched)
            resetSequences(db)
        }
    }

    private fun writeUsers(
        db: DSLContext,
        plan: ImportPlan,
    ) {
        insert(
            db,
            APP_USER,
            listOf(
                APP_USER.ID,
                APP_USER.USERNAME,
                APP_USER.DISPLAY_NAME,
                APP_USER.EMAIL,
                APP_USER.PASSWORD_HASH,
                APP_USER.CREATED_AT,
                APP_USER.PROFILE_PUBLIC,
            ),
            plan.users.map {
                // Public like on the old site (Leon, 12 Dec), set explicitly so a column default can't change it.
                listOf(
                    it.id,
                    it.username,
                    it.displayName,
                    it.email,
                    it.passwordHash,
                    it.createdAt.orNow(),
                    true,
                )
            },
        )
        insert(
            db,
            USER_PERMISSION,
            listOf(USER_PERMISSION.USER_ID, USER_PERMISSION.PERMISSION, USER_PERMISSION.GRANTED_AT),
            plan.permissions.map { listOf(it.userId, it.permission, it.grantedAt.orNow()) },
        )
        insert(
            db,
            USER_SETTING,
            listOf(USER_SETTING.USER_ID, USER_SETTING.DIGEST_INTERVAL, USER_SETTING.DIGEST_DAY),
            plan.settings.map { listOf(it.userId, it.digestInterval, it.digestDay?.toShort()) },
        )
    }

    private fun writeGroup(
        db: DSLContext,
        plan: ImportPlan,
        titles: Map<Long, Long>,
    ): Long {
        val groupId =
            db
                .insertInto(USER_GROUP)
                .set(USER_GROUP.NAME, LEGACY_GROUP_NAME)
                .set(USER_GROUP.SLUG, LEGACY_GROUP_SLUG)
                // The old site served every GET without a login.
                .set(USER_GROUP.PUBLIC, true)
                .set(USER_GROUP.MOVIES_ENABLED, true)
                .set(USER_GROUP.SHOWS_ENABLED, true)
                .returning(USER_GROUP.ID)
                .fetchSingle()
                .id
        insert(
            db,
            GROUP_MEMBER,
            listOf(GROUP_MEMBER.GROUP_ID, GROUP_MEMBER.USER_ID, GROUP_MEMBER.JOINED_AT),
            plan.users.map { listOf(groupId, it.id, it.createdAt.orNow()) },
        )
        insert(
            db,
            GROUP_TITLE,
            listOf(GROUP_TITLE.GROUP_ID, GROUP_TITLE.TITLE_ID, GROUP_TITLE.ADDED_BY, GROUP_TITLE.ADDED_AT),
            plan.groupTitles
                .mapNotNull { g ->
                    titles[g.movieId]?.let { listOf(groupId, it, g.addedBy, g.addedAt.orNow()) }
                }.distinctBy { it[1] },
        )
        return groupId
    }

    private fun writeOpinions(
        db: DSLContext,
        plan: ImportPlan,
        titles: Map<Long, Long>,
    ) {
        insert(
            db,
            TITLE_STATE,
            listOf(
                TITLE_STATE.USER_ID,
                TITLE_STATE.TITLE_ID,
                TITLE_STATE.ANSWER,
                TITLE_STATE.WANT_TO_SEE,
                TITLE_STATE.ANSWERED_AT,
                TITLE_STATE.UPDATED_AT,
            ),
            plan.states.mapNotNull { s ->
                titles[s.movieId]?.let {
                    listOf(
                        s.userId,
                        it,
                        s.answer,
                        s.wantToSee,
                        s.answeredAt,
                        s.updatedAt.orNow(),
                    )
                }
            },
        )
        insert(
            db,
            RATING,
            listOf(
                RATING.USER_ID,
                RATING.TITLE_ID,
                RATING.SCORE,
                RATING.REVIEW,
                RATING.VISIBILITY,
                RATING.LATEST,
                RATING.CREATED_AT,
                RATING.SUPERSEDED_AT,
            ),
            plan.ratings.mapNotNull { r ->
                titles[r.movieId]?.let {
                    listOf(r.userId, it, r.score, r.review, PUBLIC, r.latest, r.createdAt.orNow(), r.supersededAt)
                }
            },
        )
        insert(
            db,
            ANSWER_VERSION,
            listOf(
                ANSWER_VERSION.USER_ID,
                ANSWER_VERSION.TITLE_ID,
                ANSWER_VERSION.ANSWER,
                ANSWER_VERSION.CREATED_AT,
                ANSWER_VERSION.SUPERSEDED_AT,
            ),
            plan.answers.mapNotNull { a ->
                titles[a.movieId]?.let { listOf(a.userId, it, a.answer, a.createdAt.orNow(), a.supersededAt) }
            },
        )
    }

    private fun writeWatchesAndComments(
        db: DSLContext,
        plan: ImportPlan,
        titles: Map<Long, Long>,
    ) {
        insert(
            db,
            WATCH,
            listOf(WATCH.USER_ID, WATCH.TITLE_ID, WATCH.PRECISION, WATCH.SOURCE, WATCH.CREATED_AT),
            plan.watches.mapNotNull { w ->
                titles[w.movieId]?.let { listOf(w.userId, it, "none", SOURCE, w.createdAt.orNow()) }
            },
        )
        insert(
            db,
            COMMENT,
            listOf(COMMENT.AUTHOR_ID, COMMENT.TITLE_ID, COMMENT.BODY_MD, COMMENT.VISIBILITY, COMMENT.CREATED_AT),
            plan.comments.mapNotNull { c ->
                titles[c.movieId]?.let { listOf(c.authorId, it, c.body, PUBLIC, c.createdAt.orNow()) }
            },
        )
    }

    private fun writeLists(
        db: DSLContext,
        plan: ImportPlan,
        titles: Map<Long, Long>,
        groupId: Long,
    ) {
        insert(
            db,
            LIST,
            listOf(LIST.ID, LIST.OWNER_GROUP_ID, LIST.NAME, LIST.SLUG, LIST.DESCRIPTION, LIST.ORDERED, LIST.CREATED_AT),
            plan.lists.map { listOf(it.id, groupId, it.name, it.slug, it.description, false, it.createdAt.orNow()) },
        )
        insert(
            db,
            LIST_ITEM,
            listOf(LIST_ITEM.LIST_ID, LIST_ITEM.TITLE_ID, LIST_ITEM.POSITION, LIST_ITEM.ADDED_AT),
            plan.lists.flatMap { l ->
                l.movieIds
                    .mapNotNull { titles[it] }
                    .distinct()
                    .mapIndexed { i, titleId -> listOf(l.id, titleId, i + 1, l.createdAt.orNow()) }
            },
        )
    }

    private fun writeRest(
        db: DSLContext,
        plan: ImportPlan,
        titles: Map<Long, Long>,
    ) {
        insert(
            db,
            FIELD_HISTORY,
            listOf(
                FIELD_HISTORY.TITLE_ID,
                FIELD_HISTORY.FIELD,
                FIELD_HISTORY.OLD_VALUE,
                FIELD_HISTORY.NEW_VALUE,
                FIELD_HISTORY.AT,
                FIELD_HISTORY.SOURCE,
            ),
            plan.fieldHistory.mapNotNull { f ->
                titles[f.movieId]?.let { listOf(it, f.field, f.oldValue, f.newValue, f.at.orNow(), SOURCE) }
            },
        )
        insert(db, MEME_QUOTE, listOf(MEME_QUOTE.ID, MEME_QUOTE.QUOTE), plan.memeQuotes.map { listOf(it.id, it.quote) })
        insert(
            db,
            MEME_IMAGE,
            listOf(
                MEME_IMAGE.ID,
                MEME_IMAGE.IMG_SRC,
                MEME_IMAGE.IMG_SUBTITLE,
                MEME_IMAGE.IMG_WIDTH,
                MEME_IMAGE.IMG_HEIGHT,
            ),
            plan.memeImages.map { listOf(it.id, it.src, it.subtitle, it.width, it.height) },
        )
    }

    /**
     * The old history in the feed, each line on its own date: every score and review version, the
     * films someone added, and the comments. Rows that got the run's time for lack of a date stay out.
     */
    private fun writeActivity(
        db: DSLContext,
        groupId: Long,
    ) {
        val reviewed = RATING.REVIEW.isNotNull.and(DSL.trim(RATING.REVIEW).ne(""))
        db
            .insertInto(ACTIVITY, ACTIVITY.ACTOR_ID, ACTIVITY.KIND, ACTIVITY.TITLE_ID, ACTIVITY.RATING_ID, ACTIVITY.AT)
            .select(
                db
                    .select(
                        RATING.USER_ID,
                        DSL.`when`(reviewed, DSL.inline(REVIEW_KIND)).otherwise(DSL.inline(RATING_KIND)),
                        RATING.TITLE_ID,
                        RATING.ID,
                        RATING.CREATED_AT,
                    ).from(RATING)
                    .where(RATING.CREATED_AT.ne(now), RATING.SCORE.isNotNull.or(reviewed)),
            ).execute()
        db
            .insertInto(ACTIVITY, ACTIVITY.ACTOR_ID, ACTIVITY.KIND, ACTIVITY.TITLE_ID, ACTIVITY.GROUP_ID, ACTIVITY.AT)
            .select(
                db
                    .select(
                        GROUP_TITLE.ADDED_BY,
                        DSL.inline(ADDED_KIND),
                        GROUP_TITLE.TITLE_ID,
                        GROUP_TITLE.GROUP_ID,
                        GROUP_TITLE.ADDED_AT,
                    ).from(GROUP_TITLE)
                    .where(
                        GROUP_TITLE.GROUP_ID.eq(groupId),
                        GROUP_TITLE.ADDED_BY.isNotNull,
                        GROUP_TITLE.ADDED_AT.ne(now),
                    ),
            ).execute()
        db
            .insertInto(ACTIVITY, ACTIVITY.ACTOR_ID, ACTIVITY.KIND, ACTIVITY.TITLE_ID, ACTIVITY.COMMENT_ID, ACTIVITY.AT)
            .select(
                db
                    .select(
                        COMMENT.AUTHOR_ID,
                        DSL.inline(COMMENT_KIND),
                        COMMENT.TITLE_ID,
                        COMMENT.ID,
                        COMMENT.CREATED_AT,
                    ).from(COMMENT)
                    .where(COMMENT.CREATED_AT.ne(now)),
            ).execute()
    }

    private fun writeUnmatched(
        db: DSLContext,
        pending: Map<Long, PendingOpinions>,
        unmatched: List<UnmatchedMovie>,
    ) {
        insert(
            db,
            UNMATCHED_TITLE,
            listOf(
                UNMATCHED_TITLE.OLD_MOVIE_ID,
                UNMATCHED_TITLE.IMDB_ID,
                UNMATCHED_TITLE.OLD_TITLE,
                UNMATCHED_TITLE.YEAR,
                UNMATCHED_TITLE.CANDIDATES,
                UNMATCHED_TITLE.PENDING,
            ),
            unmatched.map {
                listOf(
                    it.movieId,
                    it.imdbId,
                    it.title,
                    it.year?.toShort(),
                    JSONB.valueOf(json(it.candidates)),
                    JSONB.valueOf(json(pending[it.movieId] ?: PendingOpinions())),
                )
            },
        )
    }

    /** Old ids were written as is; new rows must start above them. Titles keep their own floor. */
    private fun resetSequences(db: DSLContext) {
        listOf(APP_USER, LIST, MEME_QUOTE, MEME_IMAGE, USER_GROUP, UNMATCHED_TITLE).forEach { table ->
            val sequence = "pg_get_serial_sequence('${table.name}', 'id')"
            db.execute("select setval($sequence, coalesce((select max(id) from ${table.name}), 0) + 1, false)")
        }
        val titles = "pg_get_serial_sequence('${TITLE.name}', 'id')"
        db.execute("select setval($titles, greatest((select max(id) from ${TITLE.name}) + 1, $TITLE_ID_FLOOR), false)")
    }

    private fun OffsetDateTime?.orNow() = this ?: now

    companion object {
        const val SOURCE = "import_lijstr"
        const val LEGACY_GROUP_NAME = "De Lijstr OG"
        const val LEGACY_GROUP_SLUG = "de-lijstr-og"

        /** The old site showed every review and comment logged out; members-only is per item later. */
        private const val PUBLIC = "public"
        private const val TITLE_ID_FLOOR = 100_000

        /** Feed line kinds, as the social module stores them. */
        private const val RATING_KIND = "rating"
        private const val REVIEW_KIND = "review"
        private const val ADDED_KIND = "group_title_added"
        private const val COMMENT_KIND = "comment"
    }
}

private const val BATCH = 1_000

/** Multi-row inserts in chunks. */
private fun insert(
    db: DSLContext,
    table: Table<*>,
    fields: List<Field<*>>,
    rows: List<List<Any?>>,
) {
    rows.chunked(BATCH).forEach { chunk ->
        chunk.fold(db.insertInto(table, fields)) { q, row -> q.values(row) }.execute()
    }
}

data class UnmatchedMovie(
    val movieId: Long,
    val imdbId: String,
    val title: String,
    val year: Int?,
    val candidates: List<Any>,
)

/** What an unmatched movie carries until an admin picks its TMDB title (stored as JSON). */
data class PendingOpinions(
    val groupTitle: GroupTitleRow? = null,
    val states: List<StateRow> = emptyList(),
    val ratings: List<RatingRow> = emptyList(),
    val watches: List<WatchRow> = emptyList(),
    val comments: List<CommentRow> = emptyList(),
    val listIds: List<Long> = emptyList(),
    val fieldHistory: List<FieldHistoryRow> = emptyList(),
    val answers: List<AnswerRow> = emptyList(),
) {
    val rowCount: Int get() =
        states.size + ratings.size + watches.size + comments.size + listIds.size +
            fieldHistory.size + answers.size

    companion object {
        fun split(
            plan: ImportPlan,
            movieIds: Set<Long>,
        ): Map<Long, PendingOpinions> =
            movieIds.associateWith { id ->
                PendingOpinions(
                    groupTitle = plan.groupTitles.firstOrNull { it.movieId == id },
                    states = plan.states.filter { it.movieId == id },
                    ratings = plan.ratings.filter { it.movieId == id },
                    watches = plan.watches.filter { it.movieId == id },
                    comments = plan.comments.filter { it.movieId == id },
                    listIds = plan.lists.filter { id in it.movieIds }.map { it.id },
                    fieldHistory = plan.fieldHistory.filter { it.movieId == id },
                    answers = plan.answers.filter { it.movieId == id },
                )
            }
    }
}
