package nl.lijstr.opinions.list

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** One person's take on one title, in the compact list shape. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class Op(
    val u: Long,
    val a: Answer,
    val s: Double? = null,
    /** true = wil zien, absent otherwise. */
    val w: Boolean? = null,
    /** true = has a review the viewer may read. */
    val r: Boolean? = null,
    /** Last activity day (answer, score, review or comment), Europe/Amsterdam. */
    val d: LocalDate? = null,
    /** Overlay only: "Laat maar", never ask for a score. */
    val noScoreOk: Boolean? = null,
)

data class TitleOps(
    val ops: Map<Long, List<Op>>,
    /** Comments per title by the given people. */
    val comments: Map<Long, Int>,
    /** Day of the newest of those comments per title. */
    val commented: Map<Long, LocalDate> = emptyMap(),
)

/** Answers, latest scores and comment activity of a set of people on a set of titles. */
@Component
class GroupOpinionReads(
    private val db: DSLContext,
) {
    /** [membersOnly] = the viewer is a member, so members-only reviews and comments count. */
    fun read(
        titleIds: Collection<Long>,
        owners: Collection<Long>,
        membersOnly: Boolean,
    ): TitleOps {
        if (titleIds.isEmpty() || owners.isEmpty()) return TitleOps(emptyMap(), emptyMap())
        val titles = DSL.any(*titleIds.toTypedArray())
        val people = DSL.any(*owners.toTypedArray())
        val states =
            db
                .selectFrom(TITLE_STATE)
                .where(TITLE_STATE.TITLE_ID.eq(titles), TITLE_STATE.USER_ID.eq(people))
                .fetch()
                .associateBy { it.titleId to it.userId }
        val ratings =
            db
                .selectFrom(RATING)
                .where(
                    RATING.TITLE_ID.eq(titles),
                    RATING.USER_ID.eq(people),
                    RATING.LATEST.isTrue,
                    RATING.SEASON_ID.isNull,
                ).fetch()
                .associateBy { it.titleId to it.userId }
        val visible = if (membersOnly) DSL.noCondition() else COMMENT.VISIBILITY.eq("public")
        val lastComment = DSL.max(COMMENT.CREATED_AT)
        val commentRows =
            db
                .select(COMMENT.TITLE_ID, COMMENT.AUTHOR_ID, DSL.count(), lastComment)
                .from(COMMENT)
                .where(COMMENT.TITLE_ID.eq(titles), COMMENT.AUTHOR_ID.eq(people), COMMENT.DELETED_AT.isNull, visible)
                .groupBy(COMMENT.TITLE_ID, COMMENT.AUTHOR_ID)
                .fetch()
        val lastComments = commentRows.associate { (it.value1() to it.value2()) to it.value4() }
        val comments = commentRows.groupBy({ it.value1() }, { it.value3() }).mapValues { it.value.sum() }
        val commented =
            commentRows
                .groupBy(
                    { it.value1() },
                    { it.value4() },
                ).mapValues { day(*it.value.toTypedArray()) }
        val ops =
            (states.keys + ratings.keys).groupBy({ it.first }, { it.second }).mapValues { (titleId, users) ->
                users.distinct().sorted().map { user ->
                    val key = titleId to user
                    val state = states[key]
                    val rating = ratings[key]
                    val review = rating?.review != null && (membersOnly || rating.visibility == "public")
                    Op(
                        u = user,
                        a =
                            state?.let { Answer.of(it.answer) }
                                ?: if (rating?.score != null) Answer.YES else Answer.NONE,
                        s = rating?.score?.toDouble(),
                        w = state?.wantToSee?.takeIf { it },
                        r = review.takeIf { it },
                        d = day(state?.answeredAt, rating?.createdAt, lastComments[key]),
                        noScoreOk = state?.noScoreOk?.takeIf { it },
                    )
                }
            }
        return TitleOps(ops, comments, commented.mapNotNull { (id, d) -> d?.let { id to it } }.toMap())
    }

    /** Per title, the newest answer, score or comment by [owners]: picks the rows a head needs. */
    fun lastActivity(
        titleIds: Collection<Long>,
        owners: Collection<Long>,
        membersOnly: Boolean,
    ): Map<Long, LocalDate> {
        if (titleIds.isEmpty() || owners.isEmpty()) return emptyMap()
        val titles = DSL.any(*titleIds.toTypedArray())
        val people = DSL.any(*owners.toTypedArray())
        val visible = if (membersOnly) DSL.noCondition() else COMMENT.VISIBILITY.eq("public")
        val answered =
            db
                .select(TITLE_STATE.TITLE_ID, DSL.max(TITLE_STATE.ANSWERED_AT))
                .from(TITLE_STATE)
                .where(TITLE_STATE.TITLE_ID.eq(titles), TITLE_STATE.USER_ID.eq(people))
                .groupBy(TITLE_STATE.TITLE_ID)
        val rated =
            db
                .select(RATING.TITLE_ID, DSL.max(RATING.CREATED_AT))
                .from(RATING)
                .where(
                    RATING.TITLE_ID.eq(titles),
                    RATING.USER_ID.eq(people),
                    RATING.LATEST.isTrue,
                    RATING.SEASON_ID.isNull,
                ).groupBy(RATING.TITLE_ID)
        val commented =
            db
                .select(COMMENT.TITLE_ID, DSL.max(COMMENT.CREATED_AT))
                .from(COMMENT)
                .where(COMMENT.TITLE_ID.eq(titles), COMMENT.AUTHOR_ID.eq(people), COMMENT.DELETED_AT.isNull, visible)
                .groupBy(COMMENT.TITLE_ID)
        return answered
            .unionAll(rated)
            .unionAll(commented)
            .fetch()
            .groupBy({ it.value1() }, { it.value2() })
            .mapNotNull { (id, at) -> day(*at.toTypedArray())?.let { id to it } }
            .toMap()
    }

    private fun day(vararg at: OffsetDateTime?): LocalDate? =
        at
            .filterNotNull()
            .maxOrNull()
            ?.atZoneSameInstant(AMSTERDAM)
            ?.toLocalDate()

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
