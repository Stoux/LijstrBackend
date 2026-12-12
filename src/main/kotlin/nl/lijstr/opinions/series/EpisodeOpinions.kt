package nl.lijstr.opinions.series

import nl.lijstr.platform.jooq.Tables.EPISODE_OPINION
import nl.lijstr.platform.jooq.Tables.REACTION
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.OffsetDateTime

/** One person's number and/or thumb on one episode. */
data class EpisodeMark(
    val userId: Long,
    val episodeId: Long,
    val score: Double?,
    val thumb: Int?,
)

/** Episode numbers, thumbs and emoji reactions. They overwrite: no history (OPEN-QUESTIONS §39). */
@Repository
class EpisodeOpinions(
    private val db: DSLContext,
    private val clock: Clock,
) {
    fun marks(
        userIds: Collection<Long>,
        episodeIds: Collection<Long>,
    ): List<EpisodeMark> =
        if (userIds.isEmpty() || episodeIds.isEmpty()) {
            emptyList()
        } else {
            db
                .selectFrom(EPISODE_OPINION)
                .where(
                    EPISODE_OPINION.USER_ID.`in`(userIds),
                    EPISODE_OPINION.EPISODE_ID.eq(DSL.any(*episodeIds.toTypedArray())),
                ).fetch { EpisodeMark(it.userId, it.episodeId, it.score?.toDouble(), it.thumb?.toInt()) }
        }

    /** Both null removes the row. */
    fun set(
        userId: Long,
        episodeId: Long,
        score: Double?,
        thumb: Int?,
    ) {
        if (score == null && thumb == null) {
            db
                .deleteFrom(
                    EPISODE_OPINION,
                ).where(EPISODE_OPINION.USER_ID.eq(userId), EPISODE_OPINION.EPISODE_ID.eq(episodeId))
                .execute()
            return
        }
        val value = score?.let(BigDecimal::valueOf)
        db
            .insertInto(EPISODE_OPINION)
            .set(EPISODE_OPINION.USER_ID, userId)
            .set(EPISODE_OPINION.EPISODE_ID, episodeId)
            .set(EPISODE_OPINION.SCORE, value)
            .set(EPISODE_OPINION.THUMB, thumb?.toShort())
            .onConflict(EPISODE_OPINION.USER_ID, EPISODE_OPINION.EPISODE_ID)
            .doUpdate()
            .set(EPISODE_OPINION.SCORE, value)
            .set(EPISODE_OPINION.THUMB, thumb?.toShort())
            .execute()
    }

    /** Reactions per (user, episode). */
    fun reactions(
        userIds: Collection<Long>,
        episodeIds: Collection<Long>,
    ): Map<Pair<Long, Long>, List<String>> =
        if (userIds.isEmpty() || episodeIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(REACTION.USER_ID, REACTION.TARGET_ID, REACTION.EMOJI)
                .from(REACTION)
                .where(
                    REACTION.TARGET.eq(EPISODE),
                    REACTION.USER_ID.`in`(userIds),
                    REACTION.TARGET_ID.eq(DSL.any(*episodeIds.toTypedArray())),
                ).orderBy(REACTION.CREATED_AT)
                .fetchGroups({ it.value1() to it.value2() }, { it.value3() })
        }

    fun react(
        userId: Long,
        episodeId: Long,
        emoji: String,
        on: Boolean,
    ) {
        if (on) {
            db
                .insertInto(REACTION)
                .set(REACTION.USER_ID, userId)
                .set(REACTION.TARGET, EPISODE)
                .set(REACTION.TARGET_ID, episodeId)
                .set(REACTION.EMOJI, emoji)
                .set(REACTION.CREATED_AT, OffsetDateTime.now(clock))
                .onConflictDoNothing()
                .execute()
        } else {
            db
                .deleteFrom(REACTION)
                .where(
                    REACTION.USER_ID.eq(userId),
                    REACTION.TARGET.eq(EPISODE),
                    REACTION.TARGET_ID.eq(episodeId),
                    REACTION.EMOJI.eq(emoji),
                ).execute()
        }
    }

    private companion object {
        const val EPISODE = "episode"
    }
}
