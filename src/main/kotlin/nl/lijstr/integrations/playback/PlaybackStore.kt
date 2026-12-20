package nl.lijstr.integrations.playback

import nl.lijstr.integrations.PlaybackLogged
import nl.lijstr.platform.jooq.Tables.PLAYBACK
import nl.lijstr.platform.jooq.Tables.SEEN_SUGGESTION
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class Suggestion(
    val id: Long,
    val userId: Long,
    val titleId: Long,
    val episodeIds: List<Long>,
    val connectionId: Long,
    val createdAt: OffsetDateTime,
    val resolved: String?,
)

data class RecordedPlay(
    val id: Long,
    val episodeId: Long?,
    val playedAt: OffsetDateTime,
)

/**
 * Playbacks and the suggestions they feed, and the watch a confirm writes. `seen_suggestion`,
 * `watch` and `title_state` belong to watching / opinions; integrations writes them directly
 * until those modules offer an API (lead, 12 Dec).
 */
@Component
class PlaybackStore(
    private val dsl: DSLContext,
    private val events: ApplicationEventPublisher,
) {
    /** Until the transaction ends, nobody else records plays for this user. */
    fun lock(userId: Long) {
        dsl.execute("select pg_advisory_xact_lock(hashtextextended(?, 0))", "playback:$userId")
    }

    fun context(
        connectionId: Long,
        userId: Long,
        serverItemId: String,
        titleId: Long,
        episodeId: Long?,
    ): PlaybackContext {
        val plays =
            dsl
                .select(PLAYBACK.PLAYED_AT)
                .from(PLAYBACK)
                .where(
                    PLAYBACK.CONNECTION_ID.eq(connectionId),
                    PLAYBACK.USER_ID.eq(userId),
                    PLAYBACK.SERVER_ITEM_ID.eq(serverItemId),
                    // a file can hold two episodes: each its own play
                    episodeId?.let { PLAYBACK.EPISODE_ID.eq(it) } ?: PLAYBACK.EPISODE_ID.isNull,
                ).fetch(PLAYBACK.PLAYED_AT)
                .mapNotNull { it?.toInstant() }
        val watches =
            dsl
                .select(WATCH.WATCHED_AT)
                .from(WATCH)
                .where(WATCH.USER_ID.eq(userId), WATCH.TITLE_ID.eq(titleId), WATCH.WATCHED_AT.isNotNull)
                .and(episodeId?.let { WATCH.EPISODE_ID.eq(it) } ?: WATCH.EPISODE_ID.isNull)
                .fetch(WATCH.WATCHED_AT)
                .mapNotNull { it?.toInstant() }
        val open =
            dsl
                .selectFrom(SEEN_SUGGESTION)
                .where(
                    SEEN_SUGGESTION.USER_ID.eq(userId),
                    SEEN_SUGGESTION.TITLE_ID.eq(titleId),
                    SEEN_SUGGESTION.CONNECTION_ID.eq(connectionId),
                    SEEN_SUGGESTION.REASON.eq(PLAYBACK_REASON),
                    SEEN_SUGGESTION.RESOLVED.isNull,
                ).orderBy(SEEN_SUGGESTION.ID.desc())
                .limit(1)
                .fetchOne()
                ?.let { OpenSuggestion(it.id!!, it.episodeIds?.toList().orEmpty()) }
        return PlaybackContext(plays, watches, open)
    }

    fun newSuggestion(
        userId: Long,
        titleId: Long,
        episodeId: Long?,
        connectionId: Long,
    ): Long =
        dsl
            .insertInto(SEEN_SUGGESTION)
            .set(SEEN_SUGGESTION.USER_ID, userId)
            .set(SEEN_SUGGESTION.TITLE_ID, titleId)
            .set(SEEN_SUGGESTION.EPISODE_IDS, episodeId?.let { arrayOf(it) })
            .set(SEEN_SUGGESTION.CONNECTION_ID, connectionId)
            .set(SEEN_SUGGESTION.REASON, PLAYBACK_REASON)
            .returning(SEEN_SUGGESTION.ID)
            .fetchSingle()
            .id

    fun setEpisodes(
        suggestionId: Long,
        episodeIds: List<Long>,
    ) {
        dsl
            .update(SEEN_SUGGESTION)
            .set(SEEN_SUGGESTION.EPISODE_IDS, episodeIds.toTypedArray())
            .where(SEEN_SUGGESTION.ID.eq(suggestionId))
            .execute()
    }

    fun insertPlay(
        connectionId: Long,
        userId: Long,
        serverItemId: String,
        titleId: Long,
        episodeId: Long?,
        playedAt: Instant,
        suggestionId: Long,
    ) {
        dsl
            .insertInto(PLAYBACK)
            .set(PLAYBACK.CONNECTION_ID, connectionId)
            .set(PLAYBACK.USER_ID, userId)
            .set(PLAYBACK.SERVER_ITEM_ID, serverItemId)
            .set(PLAYBACK.TITLE_ID, titleId)
            .set(PLAYBACK.EPISODE_ID, episodeId)
            .set(PLAYBACK.PLAYED_AT, playedAt.atOffset(ZoneOffset.UTC))
            .set(PLAYBACK.SUGGESTION_ID, suggestionId)
            .execute()
    }

    /** Only playback suggestions; tags from other people are watching's. */
    fun find(id: Long): Suggestion? =
        dsl
            .selectFrom(SEEN_SUGGESTION)
            .where(
                SEEN_SUGGESTION.ID.eq(id),
                SEEN_SUGGESTION.REASON.eq(PLAYBACK_REASON),
                SEEN_SUGGESTION.CONNECTION_ID.isNotNull,
            ).fetchOne()
            ?.toSuggestion()

    /** Open playback suggestions of a user, newest first. */
    fun open(userId: Long): List<Suggestion> =
        dsl
            .selectFrom(SEEN_SUGGESTION)
            .where(
                SEEN_SUGGESTION.USER_ID.eq(userId),
                SEEN_SUGGESTION.REASON.eq(PLAYBACK_REASON),
                SEEN_SUGGESTION.RESOLVED.isNull,
                SEEN_SUGGESTION.CONNECTION_ID.isNotNull,
            ).orderBy(SEEN_SUGGESTION.CREATED_AT.desc(), SEEN_SUGGESTION.ID.desc())
            .fetch()
            .map { it.toSuggestion() }

    fun plays(suggestionIds: Collection<Long>): Map<Long, List<RecordedPlay>> =
        dsl
            .selectFrom(PLAYBACK)
            .where(PLAYBACK.SUGGESTION_ID.`in`(suggestionIds))
            .orderBy(PLAYBACK.PLAYED_AT)
            .fetch()
            .groupBy({ it.suggestionId!! }, { RecordedPlay(it.id!!, it.episodeId, it.playedAt!!) })

    /**
     * Confirms: one dated watch per recorded play (only [episodeIds] for shows when given), a movie
     * marked seen and off the watchlist, the suggestion resolved. Show status follows from the
     * episode watches, so shows' title state is left alone. Returns the watches written.
     */
    fun confirm(
        s: Suggestion,
        episodeIds: Set<Long>?,
    ): Int {
        val written = write(s, episodeIds)
        if (written > 0) events.publishEvent(PlaybackLogged(s.userId, s.titleId))
        return written
    }

    private fun write(
        s: Suggestion,
        episodeIds: Set<Long>?,
    ): Int =
        dsl.transactionResult { tx ->
            val db = tx.dsl()
            val plays =
                plays(listOf(s.id))[s.id].orEmpty().filter {
                    episodeIds == null || it.episodeId == null ||
                        it.episodeId in episodeIds
                }
            plays.forEach { p ->
                db
                    .insertInto(WATCH)
                    .set(WATCH.USER_ID, s.userId)
                    .set(WATCH.TITLE_ID, s.titleId)
                    .set(WATCH.EPISODE_ID, p.episodeId)
                    .set(WATCH.WATCHED_AT, p.playedAt)
                    .set(WATCH.PRECISION, "exact")
                    .set(WATCH.PARTIAL, false)
                    .set(WATCH.WHERE_KIND, "server")
                    .set(WATCH.WHERE_CONNECTION_ID, s.connectionId)
                    .set(WATCH.SOURCE, "playback")
                    .execute()
            }
            if (plays.any { it.episodeId == null }) markSeen(db, s.userId, s.titleId)
            resolve(db, s.id, "confirmed")
            plays.size
        }

    fun dismiss(id: Long) = resolve(dsl, id, "dismissed")

    private fun markSeen(
        db: DSLContext,
        userId: Long,
        titleId: Long,
    ) {
        db
            .insertInto(TITLE_STATE)
            .set(TITLE_STATE.USER_ID, userId)
            .set(TITLE_STATE.TITLE_ID, titleId)
            .set(TITLE_STATE.ANSWER, "yes")
            .set(TITLE_STATE.WANT_TO_SEE, false)
            .set(TITLE_STATE.ANSWERED_AT, now())
            .onConflict(TITLE_STATE.USER_ID, TITLE_STATE.TITLE_ID)
            .doUpdate()
            .set(TITLE_STATE.ANSWER, "yes")
            .set(TITLE_STATE.WANT_TO_SEE, false)
            .set(TITLE_STATE.ANSWERED_AT, DSL.coalesce(TITLE_STATE.ANSWERED_AT, DSL.value(now())))
            .execute()
    }

    private fun resolve(
        db: DSLContext,
        id: Long,
        how: String,
    ) {
        db
            .update(SEEN_SUGGESTION)
            .set(SEEN_SUGGESTION.RESOLVED, how)
            .set(SEEN_SUGGESTION.RESOLVED_AT, now())
            .where(SEEN_SUGGESTION.ID.eq(id), SEEN_SUGGESTION.RESOLVED.isNull)
            .execute()
    }

    private fun org.jooq.Record.toSuggestion(): Suggestion {
        val r = into(SEEN_SUGGESTION)
        return Suggestion(
            r.id!!,
            r.userId!!,
            r.titleId!!,
            r.episodeIds?.toList().orEmpty(),
            r.connectionId!!,
            r.createdAt!!,
            r.resolved,
        )
    }

    private fun now() = OffsetDateTime.now(ZoneOffset.UTC)

    companion object {
        const val PLAYBACK_REASON = "playback"
    }
}
