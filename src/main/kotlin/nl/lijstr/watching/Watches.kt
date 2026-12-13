package nl.lijstr.watching

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.platform.jooq.Tables.SEEN_SUGGESTION
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.Tables.WATCH_WITH
import nl.lijstr.platform.jooq.tables.records.WatchRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

@Schema(enumAsRef = true)
enum class WatchPrecision(
    @get:JsonValue val code: String,
) {
    EXACT("exact"),
    DAY("day"),
    MONTH("month"),
    YEAR("year"),
    NONE("none"),
    ;

    companion object {
        fun of(code: String): WatchPrecision = entries.first { it.code == code }
    }
}

/** A title-level watch (movie, or a whole show). Undated = `precision none`, `at` null. */
data class Watch(
    val id: Long,
    val at: OffsetDateTime?,
    val precision: WatchPrecision,
    val partial: Boolean,
    val whereKind: String?,
    val with: List<Long>,
    val source: String,
)

data class NewWatch(
    val at: OffsetDateTime?,
    val precision: WatchPrecision,
    val partial: Boolean = false,
    val whereKind: String? = null,
    val with: List<Long> = emptyList(),
    val source: String = "manual",
)

/** "X denkt dat je 'm zag": someone logged a watch with you. */
data class WatchedWith(
    val suggestionId: Long,
    val userId: Long,
    val fromUserId: Long,
    val titleId: Long,
    /** Their watch: when (null = undated) and where, for "Kim keek dit op 3 dec in de bios met jou". */
    val at: OffsetDateTime? = null,
    val precision: WatchPrecision = WatchPrecision.NONE,
    val whereKind: String? = null,
    /** watched_with or movie_night. */
    val reason: String = Watches.WATCHED_WITH,
)

/** An open "met jou gezien" suggestion and when the other person said you watched. */
data class WithSuggestion(
    val id: Long,
    val titleId: Long,
    val fromUserId: Long,
    val at: OffsetDateTime?,
    val precision: WatchPrecision,
)

/** Everything a user's watches on one title were at one moment, to put back on undo. */
data class WatchSnapshot(
    val userId: Long,
    val titleId: Long,
    val records: List<WatchRecord>,
    val with: Map<Long, List<Long>>,
)

/**
 * The watch log at title level (episodes come with shows). Logging with others leaves them a
 * "X denkt dat je 'm zag" suggestion.
 */
@Service
class Watches(
    private val db: DSLContext,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    fun list(
        userId: Long,
        titleId: Long,
    ): List<Watch> {
        val records = titleWatches(userId, titleId)
        val with = withOf(records.map { it.id })
        return records
            .sortedWith(compareByDescending<WatchRecord> { it.watchedAt }.thenByDescending { it.id })
            .map { it.toWatch(with[it.id].orEmpty()) }
    }

    fun exists(
        userId: Long,
        titleId: Long,
    ): Boolean = db.fetchExists(WATCH, WATCH.USER_ID.eq(userId), WATCH.TITLE_ID.eq(titleId), WATCH.EPISODE_ID.isNull)

    /** [reason] is what the people in [NewWatch.with] see on their "X denkt dat je 'm zag". */
    fun add(
        userId: Long,
        titleId: Long,
        watch: NewWatch,
        reason: String = WATCHED_WITH,
    ): Long {
        val dated = watch.precision != WatchPrecision.NONE
        val id =
            db
                .insertInto(WATCH)
                .set(WATCH.USER_ID, userId)
                .set(WATCH.TITLE_ID, titleId)
                .set(WATCH.WATCHED_AT, if (dated) watch.at else null)
                .set(WATCH.PRECISION, if (dated && watch.at != null) watch.precision.code else WatchPrecision.NONE.code)
                .set(WATCH.PARTIAL, watch.partial)
                .set(WATCH.WHERE_KIND, watch.whereKind)
                .set(WATCH.SOURCE, watch.source)
                .set(WATCH.CREATED_AT, OffsetDateTime.now(clock))
                .returning(WATCH.ID)
                .fetchOne()
                ?.id ?: error("Insert returned no id")
        watch.with.filter { it != userId }.distinct().forEach { other ->
            db
                .insertInto(WATCH_WITH)
                .set(WATCH_WITH.WATCH_ID, id)
                .set(WATCH_WITH.USER_ID, other)
                .execute()
            suggest(other, titleId, userId, reason, watch.takeIf { dated })
        }
        return id
    }

    /** Null when it isn't [userId]'s watch. */
    fun find(
        userId: Long,
        watchId: Long,
    ): WatchRecord? = db.selectFrom(WATCH).where(WATCH.ID.eq(watchId), WATCH.USER_ID.eq(userId)).fetchOne()

    fun update(
        record: WatchRecord,
        changes: NewWatch,
    ) {
        val dated = changes.precision != WatchPrecision.NONE && changes.at != null
        record.watchedAt = if (dated) changes.at else null
        record.precision = if (dated) changes.precision.code else WatchPrecision.NONE.code
        record.partial = changes.partial
        record.whereKind = changes.whereKind
        record.store()
    }

    fun delete(watchId: Long) {
        db.deleteFrom(WATCH_WITH).where(WATCH_WITH.WATCH_ID.eq(watchId)).execute()
        db.deleteFrom(WATCH).where(WATCH.ID.eq(watchId)).execute()
    }

    fun deleteAll(
        userId: Long,
        titleId: Long,
    ) = titleWatches(userId, titleId).forEach { delete(it.id) }

    fun snapshot(
        userId: Long,
        titleId: Long,
    ): WatchSnapshot {
        val records = titleWatches(userId, titleId)
        return WatchSnapshot(userId, titleId, records, withOf(records.map { it.id }))
    }

    /** Back to [snapshot]: watches added since are removed, removed ones come back with their ids. */
    fun restore(snapshot: WatchSnapshot) {
        val keep = snapshot.records.map { it.id }.toSet()
        titleWatches(snapshot.userId, snapshot.titleId).filter { it.id !in keep }.forEach { delete(it.id) }
        snapshot.records.forEach { record ->
            val copy = db.newRecord(WATCH, record)
            db
                .insertInto(WATCH)
                .set(copy)
                .onConflict(WATCH.ID)
                .doUpdate()
                .set(copy)
                .execute()
            db.deleteFrom(WATCH_WITH).where(WATCH_WITH.WATCH_ID.eq(record.id)).execute()
            snapshot.with[record.id].orEmpty().forEach {
                db
                    .insertInto(WATCH_WITH)
                    .set(WATCH_WITH.WATCH_ID, record.id)
                    .set(WATCH_WITH.USER_ID, it)
                    .execute()
            }
        }
    }

    /** Someone's dated title-level watches on [titleIds], newest first (the diary). */
    fun diary(
        userId: Long,
        titleIds: Collection<Long>,
    ): List<Pair<Long, Watch>> =
        if (titleIds.isEmpty()) {
            emptyList()
        } else {
            db
                .selectFrom(WATCH)
                .where(WATCH.USER_ID.eq(userId), WATCH.EPISODE_ID.isNull, WATCH.WATCHED_AT.isNotNull)
                .and(WATCH.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())))
                .orderBy(WATCH.WATCHED_AT.desc())
                .limit(DIARY_MAX)
                .fetch { it.titleId to it.toWatch(emptyList()) }
        }

    /** Dated title-level watches of [userIds] on [titleId], newest first, for the timeline. */
    fun datedOn(
        titleId: Long,
        userIds: Collection<Long>,
    ): List<Pair<Long, Watch>> {
        val records =
            db
                .selectFrom(WATCH)
                .where(
                    WATCH.TITLE_ID.eq(titleId),
                    WATCH.EPISODE_ID.isNull,
                    WATCH.USER_ID.`in`(userIds),
                    WATCH.WATCHED_AT.isNotNull,
                ).orderBy(WATCH.WATCHED_AT.desc())
                .fetch()
        val with = withOf(records.map { it.id })
        return records.map { it.userId to it.toWatch(with[it.id].orEmpty()) }
    }

    /** Open "X denkt dat je 'm zag" suggestions: title id to who suggested it (null = a server). */
    fun openSuggestions(userId: Long): Map<Long, Long?> =
        db
            .select(SEEN_SUGGESTION.TITLE_ID, SEEN_SUGGESTION.FROM_USER_ID)
            .from(SEEN_SUGGESTION)
            .where(SEEN_SUGGESTION.USER_ID.eq(userId), SEEN_SUGGESTION.RESOLVED.isNull)
            .orderBy(SEEN_SUGGESTION.CREATED_AT)
            .fetchMap(SEEN_SUGGESTION.TITLE_ID, SEEN_SUGGESTION.FROM_USER_ID)

    private fun suggest(
        userId: Long,
        titleId: Long,
        fromUserId: Long,
        reason: String,
        source: NewWatch?,
    ) {
        val open =
            db.fetchExists(
                SEEN_SUGGESTION,
                SEEN_SUGGESTION.USER_ID.eq(userId),
                SEEN_SUGGESTION.TITLE_ID.eq(titleId),
                SEEN_SUGGESTION.RESOLVED.isNull,
            )
        if (open || exists(userId, titleId)) return
        val id =
            db
                .insertInto(SEEN_SUGGESTION)
                .set(SEEN_SUGGESTION.USER_ID, userId)
                .set(SEEN_SUGGESTION.TITLE_ID, titleId)
                .set(SEEN_SUGGESTION.FROM_USER_ID, fromUserId)
                .set(SEEN_SUGGESTION.REASON, reason)
                .returning(SEEN_SUGGESTION.ID)
                .fetchOne()
                ?.id ?: return
        events.publishEvent(
            WatchedWith(
                id,
                userId,
                fromUserId,
                titleId,
                source?.at,
                source?.precision ?: WatchPrecision.NONE,
                source?.whereKind,
                reason,
            ),
        )
    }

    /** An open "met jou gezien" suggestion of [userId], with the watch it came from. */
    fun withSuggestion(
        userId: Long,
        id: Long,
    ): WithSuggestion? {
        val suggestion =
            db
                .selectFrom(SEEN_SUGGESTION)
                .where(
                    SEEN_SUGGESTION.ID.eq(id),
                    SEEN_SUGGESTION.USER_ID.eq(userId),
                    SEEN_SUGGESTION.REASON.`in`(WATCHED_WITH, MOVIE_NIGHT),
                    SEEN_SUGGESTION.RESOLVED.isNull,
                ).fetchOne() ?: return null
        val source =
            db
                .select(WATCH.WATCHED_AT, WATCH.PRECISION)
                .from(WATCH)
                .join(WATCH_WITH)
                .on(WATCH_WITH.WATCH_ID.eq(WATCH.ID))
                .where(
                    WATCH.USER_ID.eq(suggestion.fromUserId),
                    WATCH.TITLE_ID.eq(suggestion.titleId),
                    WATCH_WITH.USER_ID.eq(userId),
                ).orderBy(WATCH.CREATED_AT.desc())
                .limit(1)
                .fetchOne()
        val precision = source?.value2()?.let(WatchPrecision::of) ?: WatchPrecision.NONE
        return WithSuggestion(suggestion.id, suggestion.titleId, suggestion.fromUserId, source?.value1(), precision)
    }

    fun resolveSuggestion(
        id: Long,
        confirmed: Boolean,
    ) {
        db
            .update(SEEN_SUGGESTION)
            .set(SEEN_SUGGESTION.RESOLVED, if (confirmed) "confirmed" else "dismissed")
            .set(SEEN_SUGGESTION.RESOLVED_AT, OffsetDateTime.now(clock))
            .where(SEEN_SUGGESTION.ID.eq(id))
            .execute()
    }

    private fun titleWatches(
        userId: Long,
        titleId: Long,
    ): List<WatchRecord> =
        db
            .selectFrom(WATCH)
            .where(WATCH.USER_ID.eq(userId), WATCH.TITLE_ID.eq(titleId), WATCH.EPISODE_ID.isNull)
            .fetch()

    private fun withOf(watchIds: List<Long>): Map<Long, List<Long>> =
        if (watchIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .selectFrom(WATCH_WITH)
                .where(WATCH_WITH.WATCH_ID.`in`(watchIds))
                .fetchGroups(WATCH_WITH.WATCH_ID, WATCH_WITH.USER_ID)
        }

    private fun WatchRecord.toWatch(with: List<Long>) =
        Watch(id, watchedAt, WatchPrecision.of(precision), partial, whereKind, with, source)

    companion object {
        private const val DIARY_MAX = 2_000

        /** Suggestion reasons (`seen_suggestion.reason`). */
        const val WATCHED_WITH = "watched_with"
        const val MOVIE_NIGHT = "movie_night"
    }
}
