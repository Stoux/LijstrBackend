package nl.lijstr.watching

import nl.lijstr.platform.jooq.Tables.REWATCH_RUN
import nl.lijstr.platform.jooq.Tables.SEASON_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.watching.calculation.SeasonStateKind
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

/** What one person watched of one show: in the first run, or in a rewatch run. */
data class ShowWatches(
    val episodes: Set<Long>,
    /** Latest dated watch; undated (imported) watches don't count as recent progress. */
    val lastAt: OffsetDateTime?,
)

data class StoredSeasonState(
    val userId: Long,
    val seasonId: Long,
    val kind: SeasonStateKind,
    val upto: Int?,
)

data class Run(
    val id: Long,
    val startedAt: OffsetDateTime,
)

/** One dated episode watch, for a diary. */
data class EpisodeWatch(
    val titleId: Long,
    val episodeId: Long,
    val at: OffsetDateTime,
    val precision: WatchPrecision,
    /** Set when it was part of a rewatch. */
    val runId: Long?,
)

/**
 * Episode watches, bulk season states and rewatch runs. Watches stay on episode ids, so a
 * different episode order never touches them.
 */
@Service
class EpisodeWatches(
    private val db: DSLContext,
    private val clock: Clock,
) {
    /** First-run watches per (user, title). */
    fun of(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, ShowWatches> = collect(WATCH.RUN_ID.isNull, userIds, titleIds)

    /** Dated episode watches of [userId] on [titleIds], newest first (at most [DIARY_MAX]). */
    fun diary(
        userId: Long,
        titleIds: Collection<Long>,
    ): List<EpisodeWatch> =
        if (titleIds.isEmpty()) {
            emptyList()
        } else {
            db
                .selectFrom(WATCH)
                .where(WATCH.USER_ID.eq(userId), WATCH.EPISODE_ID.isNotNull, WATCH.WATCHED_AT.isNotNull)
                .and(WATCH.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())))
                .orderBy(WATCH.WATCHED_AT.desc(), WATCH.ID.desc())
                .limit(DIARY_MAX)
                .fetch {
                    EpisodeWatch(it.titleId, it.episodeId, it.watchedAt, WatchPrecision.of(it.precision), it.runId)
                }
        }

    /** Watches inside one rewatch run. */
    fun ofRun(run: Long): ShowWatches {
        val rows =
            db
                .select(
                    WATCH.EPISODE_ID,
                    WATCH.WATCHED_AT,
                ).from(WATCH)
                .where(WATCH.RUN_ID.eq(run), WATCH.EPISODE_ID.isNotNull)
                .fetch()
        return ShowWatches(rows.map { it.value1() }.toSet(), rows.mapNotNull { it.value2() }.maxOrNull())
    }

    fun checkin(
        userId: Long,
        titleId: Long,
        episodeId: Long,
        at: OffsetDateTime?,
        run: Long?,
    ): Long =
        db
            .insertInto(WATCH)
            .set(WATCH.USER_ID, userId)
            .set(WATCH.TITLE_ID, titleId)
            .set(WATCH.EPISODE_ID, episodeId)
            .set(WATCH.RUN_ID, run)
            .set(WATCH.WATCHED_AT, at ?: OffsetDateTime.now(clock))
            .set(WATCH.PRECISION, WatchPrecision.EXACT.code)
            .set(WATCH.SOURCE, "checkin")
            .set(WATCH.CREATED_AT, OffsetDateTime.now(clock))
            .returning(WATCH.ID)
            .fetchOne()
            ?.id ?: error("Insert returned no id")

    /** Undated watches for episodes not seen yet (bulk entry in a non-aired order). */
    fun addUndated(
        userId: Long,
        titleId: Long,
        episodeIds: Collection<Long>,
    ) {
        val seen = of(listOf(userId), listOf(titleId))[userId to titleId]?.episodes.orEmpty()
        (episodeIds - seen).forEach {
            db
                .insertInto(WATCH)
                .set(WATCH.USER_ID, userId)
                .set(WATCH.TITLE_ID, titleId)
                .set(WATCH.EPISODE_ID, it)
                .set(WATCH.PRECISION, WatchPrecision.NONE.code)
                .set(WATCH.SOURCE, "bulk")
                .set(WATCH.CREATED_AT, OffsetDateTime.now(clock))
                .execute()
        }
    }

    fun seasonStates(
        userIds: Collection<Long>,
        seasonIds: Collection<Long>,
    ): List<StoredSeasonState> =
        if (userIds.isEmpty() || seasonIds.isEmpty()) {
            emptyList()
        } else {
            db
                .selectFrom(SEASON_STATE)
                .where(
                    SEASON_STATE.USER_ID.`in`(userIds),
                    SEASON_STATE.SEASON_ID.eq(DSL.any(*seasonIds.toTypedArray())),
                ).fetch {
                    StoredSeasonState(
                        it.userId,
                        it.seasonId,
                        SeasonStateKind.of(it.state),
                        it.uptoEpisode?.toInt(),
                    )
                }
        }

    /** Sets or clears ([kind] null) the bulk state of one season. */
    fun setSeasonState(
        userId: Long,
        seasonId: Long,
        kind: SeasonStateKind?,
        upto: Int?,
    ) {
        db
            .deleteFrom(
                SEASON_STATE,
            ).where(SEASON_STATE.USER_ID.eq(userId), SEASON_STATE.SEASON_ID.eq(seasonId))
            .execute()
        if (kind == null) return
        db
            .insertInto(SEASON_STATE)
            .set(SEASON_STATE.USER_ID, userId)
            .set(SEASON_STATE.SEASON_ID, seasonId)
            .set(SEASON_STATE.STATE, kind.code)
            .set(SEASON_STATE.UPTO_EPISODE, upto?.toShort().takeIf { kind == SeasonStateKind.UPTO })
            .set(SEASON_STATE.SET_AT, OffsetDateTime.now(clock))
            .execute()
    }

    /** Running rewatch per (user, title). */
    fun activeRuns(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, Run> =
        if (userIds.isEmpty() || titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .selectFrom(REWATCH_RUN)
                .where(
                    REWATCH_RUN.USER_ID.`in`(userIds),
                    REWATCH_RUN.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())),
                    REWATCH_RUN.FINISHED_AT.isNull,
                ).fetch()
                .associate { (it.userId to it.titleId) to Run(it.id, it.startedAt) }
        }

    /** Null when one is already running. */
    fun startRun(
        userId: Long,
        titleId: Long,
    ): Long? =
        try {
            db
                .insertInto(REWATCH_RUN)
                .set(REWATCH_RUN.USER_ID, userId)
                .set(REWATCH_RUN.TITLE_ID, titleId)
                .set(REWATCH_RUN.STARTED_AT, OffsetDateTime.now(clock))
                .returning(REWATCH_RUN.ID)
                .fetchOne()
                ?.id
        } catch (_: DuplicateKeyException) {
            null
        }

    /** False when nothing was running. */
    fun finishRun(
        userId: Long,
        titleId: Long,
    ): Boolean =
        db
            .update(REWATCH_RUN)
            .set(REWATCH_RUN.FINISHED_AT, OffsetDateTime.now(clock))
            .where(REWATCH_RUN.USER_ID.eq(userId), REWATCH_RUN.TITLE_ID.eq(titleId), REWATCH_RUN.FINISHED_AT.isNull)
            .execute() > 0

    /** Titles [userId] watched an episode of, most recent first (Up next candidates). */
    fun showsOf(userId: Long): List<Long> =
        db
            .select(WATCH.TITLE_ID)
            .from(WATCH)
            .where(WATCH.USER_ID.eq(userId), WATCH.EPISODE_ID.isNotNull)
            .groupBy(WATCH.TITLE_ID)
            .orderBy(DSL.max(WATCH.CREATED_AT).desc())
            .fetch(WATCH.TITLE_ID)

    /** Everyone who watched an episode of something: user to shows. */
    fun watchers(): Map<Long, Set<Long>> =
        db
            .selectDistinct(WATCH.USER_ID, WATCH.TITLE_ID)
            .from(WATCH)
            .where(WATCH.EPISODE_ID.isNotNull)
            .fetchGroups(WATCH.USER_ID, WATCH.TITLE_ID)
            .mapValues { it.value.toSet() }

    /** Shows any of [userIds] watched an episode of. */
    fun showsOf(userIds: Collection<Long>): Set<Long> =
        if (userIds.isEmpty()) {
            emptySet()
        } else {
            db
                .selectDistinct(WATCH.TITLE_ID)
                .from(WATCH)
                .where(WATCH.USER_ID.`in`(userIds), WATCH.EPISODE_ID.isNotNull)
                .fetchSet(WATCH.TITLE_ID)
        }

    private fun collect(
        condition: org.jooq.Condition,
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, ShowWatches> {
        if (userIds.isEmpty() || titleIds.isEmpty()) return emptyMap()
        return db
            .select(WATCH.USER_ID, WATCH.TITLE_ID, WATCH.EPISODE_ID, WATCH.WATCHED_AT)
            .from(WATCH)
            .where(
                condition,
                WATCH.EPISODE_ID.isNotNull,
                WATCH.USER_ID.`in`(userIds),
                WATCH.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())),
            ).fetch()
            .groupBy { it.value1() to it.value2() }
            .mapValues { (_, rows) ->
                ShowWatches(rows.map { it.value3() }.toSet(), rows.mapNotNull { it.value4() }.maxOrNull())
            }
    }

    private companion object {
        const val DIARY_MAX = 2_000
    }
}
