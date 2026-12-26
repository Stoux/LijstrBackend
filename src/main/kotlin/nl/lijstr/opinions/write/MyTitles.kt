package nl.lijstr.opinions.write

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonValue
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.catalog.Catalog
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.opinions.TitleRewatched
import nl.lijstr.opinions.WishAdded
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.requireTitle
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.Tokens
import nl.lijstr.watching.NewWatch
import nl.lijstr.watching.Watch
import nl.lijstr.watching.WatchPrecision
import nl.lijstr.watching.WatchSnapshot
import nl.lijstr.watching.Watches
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

data class MyRating(
    val id: Long,
    val s: Double?,
    val review: String?,
    val spoiler: Boolean,
    val visibility: String,
    val at: OffsetDateTime,
)

data class RatingVersion(
    val id: Long,
    val s: Double?,
    val review: String?,
    val at: OffsetDateTime,
    val supersededAt: OffsetDateTime?,
    /** Only for an old answer without a score or review (old Lijstr): what it was then. */
    val answer: Answer? = null,
)

/** Rating versions and old bare answers in one "Eerder" list, newest first. */
fun earlier(
    ratings: List<RatingVersion>,
    answers: List<RatingVersion>,
): List<RatingVersion> = (ratings + answers).sortedByDescending { it.at }

data class WatchView(
    val id: Long,
    val at: OffsetDateTime?,
    val precision: WatchPrecision,
    val partial: Boolean,
    val whereKind: String?,
    val with: List<UserRef>,
)

/** Your own opinion on a title. Writes carry [undo]: post it to `/undo/{token}` to take the write back. */
data class MyTitle(
    val titleId: Long,
    val a: Answer,
    val w: Boolean,
    val noScoreOk: Boolean,
    /** While you have no score: an imported nudge ("In 2014: ++") and where the input starts. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val hint: ImportHint? = null,
    val rating: MyRating?,
    val earlier: List<RatingVersion>,
    val watches: List<WatchView>,
    @get:Schema(description = "Only on write responses; valid 10 minutes, single use")
    val undo: String? = null,
)

data class StateChange(
    val a: Answer? = null,
    val w: Boolean? = null,
    val noScoreOk: Boolean? = null,
)

@Schema(enumAsRef = true)
enum class LogMode(
    @get:JsonValue val code: String,
) {
    /** Fix the current rating, same viewing. */
    EDIT("edit"),

    /** A new version (rewatch or changed mind); the old one moves to `earlier`. */
    NEW("new"),

    /** Only log a watch, the rating stays. */
    UNCHANGED("unchanged"),
}

data class LogEntry(
    val mode: LogMode,
    val rating: RatingInput?,
    val watch: NewWatch?,
)

/**
 * Writes to your own answer, rating versions and watches (calculations.md §7): seen is derived
 * from the watch log, so `yes` without a watch adds an undated one, and a watch clears want-to-see.
 */
@Service
class MyTitles(
    private val catalog: Catalog,
    private val store: OpinionStore,
    private val watches: Watches,
    private val users: UserDirectory,
    private val hints: ImportHints,
    private val ratingEvents: RatingEvents,
    private val transactions: TransactionTemplate,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    private val undos: Cache<String, Undo> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(
                UNDO_TTL,
            ).maximumSize(UNDO_MAX)
            .build()

    fun view(
        userId: Long,
        titleId: Long,
    ): MyTitle {
        catalog.requireTitle(titleId)
        val state = store.state(userId, titleId)
        val ratings = store.ratings(userId, titleId)
        val latest = ratings.firstOrNull { it.latest }
        val ownWatches = watches.list(userId, titleId)
        val refs = users.refs(ownWatches.flatMap { it.with }).associateBy { it.id }
        return MyTitle(
            titleId = titleId,
            a = Answer.of(state?.answer),
            w = state?.wantToSee ?: false,
            noScoreOk = state?.noScoreOk ?: false,
            hint = if (latest?.score == null) hints.of(userId, listOf(titleId))[titleId] else null,
            rating =
                latest?.let {
                    MyRating(it.id, it.score?.toDouble(), it.review, it.reviewSpoiler, it.visibility, it.createdAt)
                },
            earlier =
                earlier(
                    ratings
                        .filter { !it.latest }
                        .map { RatingVersion(it.id, it.score?.toDouble(), it.review, it.createdAt, it.supersededAt) },
                    store.answerVersions(titleId, listOf(userId))[userId].orEmpty(),
                ),
            watches = ownWatches.map { it.toView(refs) },
        )
    }

    /** Old bare answers of [userIds] on [titleId], for their "Eerder" lists. */
    fun answerVersions(
        titleId: Long,
        userIds: Collection<Long>,
    ): Map<Long, List<RatingVersion>> = store.answerVersions(titleId, userIds)

    fun changeState(
        userId: Long,
        titleId: Long,
        change: StateChange,
    ): MyTitle =
        write(userId, titleId) { now ->
            val state = store.stateForUpdate(userId, titleId)
            change.a?.let { answer ->
                if (answer == Answer.YES) {
                    if (!watches.exists(userId, titleId)) watches.add(userId, titleId, UNDATED)
                    state.wantToSee = false
                } else {
                    watches.deleteAll(userId, titleId)
                }
                if (answer.code != state.answer) state.answeredAt = now
                state.answer = answer.code
            }
            change.w?.let {
                if (it && state.wantToSee != true) events.publishEvent(WishAdded(userId, titleId))
                state.wantToSee = it
            }
            change.noScoreOk?.let { state.noScoreOk = it }
            state.store()
        }

    fun log(
        userId: Long,
        titleId: Long,
        entry: LogEntry,
    ): MyTitle {
        validate(entry)
        return write(userId, titleId) { now ->
            val state = store.stateForUpdate(userId, titleId)
            val rating = entry.rating
            if (entry.mode != LogMode.UNCHANGED) applyRating(userId, titleId, entry.mode, rating, now)
            entry.watch?.let {
                if (watches.exists(userId, titleId)) events.publishEvent(TitleRewatched(userId, titleId))
                watches.add(userId, titleId, it)
            }
            // A score or a watch means you saw it; a review alone can be a "why not".
            if (entry.watch != null || rating?.score != null) {
                if (!watches.exists(userId, titleId)) watches.add(userId, titleId, UNDATED)
                if (state.answer != Answer.YES.code) state.answeredAt = now
                state.answer = Answer.YES.code
                state.wantToSee = false
            }
            if (rating?.score != null) state.noScoreOk = false
            state.store()
        }
    }

    private fun applyRating(
        userId: Long,
        titleId: Long,
        mode: LogMode,
        rating: RatingInput?,
        now: OffsetDateTime,
    ) {
        val empty = rating == null || (rating.score == null && rating.review.isNullOrBlank())
        val saved =
            when {
                mode == LogMode.NEW -> rating?.let { store.newVersion(userId, titleId, it, now) }
                empty -> null.also { store.deleteLatest(userId, titleId) }
                else -> store.editLatest(userId, titleId, requireNotNull(rating), now)
            }
        saved?.let { ratingEvents.saved(userId, titleId, null, it) }
    }

    fun changeWatch(
        userId: Long,
        watchId: Long,
        changes: NewWatch?,
    ): MyTitle {
        val record = watches.find(userId, watchId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return write(userId, record.titleId) {
            if (changes == null) watches.delete(watchId) else watches.update(record, changes)
        }
    }

    fun undo(
        userId: Long,
        token: String,
    ): MyTitle {
        val undo =
            undos.getIfPresent(token)?.takeIf { it.userId == userId }
                ?: throw ApiException(ErrorCode.NOT_FOUND, "Nothing to undo")
        undos.invalidate(token)
        try {
            transactions.executeWithoutResult {
                store.restore(userId, undo.titleId, undo.opinions)
                watches.restore(undo.watches)
            }
        } catch (_: DataIntegrityViolationException) {
            // A reply now hangs on the rating the undo would remove.
            throw ApiException(ErrorCode.BAD_REQUEST, "Someone already replied to it", "undo_conflict")
        }
        events.publishEvent(OpinionChanged(userId, undo.titleId))
        return view(userId, undo.titleId)
    }

    private fun write(
        userId: Long,
        titleId: Long,
        change: (OffsetDateTime) -> Unit,
    ): MyTitle {
        catalog.requireTitle(titleId)
        val token = Tokens.random()
        val before =
            transactions.execute {
                Undo(userId, titleId, store.snapshot(userId, titleId), watches.snapshot(userId, titleId))
                    .also { change(OffsetDateTime.now(clock)) }
            }
        undos.put(token, requireNotNull(before))
        events.publishEvent(OpinionChanged(userId, titleId))
        return view(userId, titleId).copy(undo = token)
    }

    private fun validate(entry: LogEntry) {
        entry.rating?.score?.let {
            if (!Scores.isValid(it)) throw ApiException(ErrorCode.BAD_REQUEST, "Score 1.0-10.0", "invalid_score")
        }
        if (entry.mode == LogMode.UNCHANGED && entry.watch == null) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Nothing to log", "empty_log")
        }
    }

    private fun Watch.toView(refs: Map<Long, UserRef>) =
        WatchView(id, at, precision, partial, whereKind, with.mapNotNull(refs::get))

    private data class Undo(
        val userId: Long,
        val titleId: Long,
        val opinions: OpinionRows,
        val watches: WatchSnapshot,
    )

    private companion object {
        val UNDO_TTL: Duration = Duration.ofMinutes(10)
        const val UNDO_MAX = 10_000L
        val UNDATED = NewWatch(at = null, precision = WatchPrecision.NONE)
    }
}
