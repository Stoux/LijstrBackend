package nl.lijstr.opinions.title

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.watching.Watches
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

@Schema(enumAsRef = true)
enum class TimelineKind(
    @get:JsonValue val code: String,
) {
    RATING("rating"),
    RERATING("rerating"),
    WATCH("watch"),
    COMMENT("comment"),
    ADDED("added"),
    FIELD("field"),
    SCORE("score"),
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TimelineEvent(
    val at: OffsetDateTime,
    val kind: TimelineKind,
    val user: Long? = null,
    val s: Double? = null,
    val previous: Double? = null,
    val partial: Boolean? = null,
    val commentId: Long? = null,
    val onUser: Long? = null,
    val field: String? = null,
    val from: String? = null,
    val to: String? = null,
    val source: String? = null,
)

/** Everything that happened to a title, newest first: opinions of visible people plus catalog changes. */
@Service
class TitleTimeline(
    private val db: DSLContext,
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val watches: Watches,
) {
    fun of(
        viewer: Long?,
        group: ViewedGroup,
        titleId: Long,
    ): List<TimelineEvent> {
        val people = visibility.visibleOwners(viewer, ContentKind.MOVIES, group.ref.id)
        return (
            ratings(titleId, people, group.member) + comments(titleId, people, group.member) +
                watched(titleId, people) +
                added(group, titleId) + catalog(titleId)
        ).sortedByDescending { it.at }
            .take(LIMIT)
    }

    private fun ratings(
        titleId: Long,
        people: Set<Long>,
        member: Boolean,
    ): List<TimelineEvent> =
        db
            .selectFrom(RATING)
            .where(RATING.TITLE_ID.eq(titleId), RATING.SEASON_ID.isNull, RATING.USER_ID.`in`(people))
            .and(if (member) DSL.noCondition() else RATING.VISIBILITY.eq("public"))
            .orderBy(RATING.USER_ID, RATING.CREATED_AT)
            .fetchGroups(RATING.USER_ID)
            .values
            .flatMap { versions ->
                versions.mapIndexed { i, r ->
                    val previous = versions.getOrNull(i - 1)?.score?.toDouble()
                    val kind = if (i == 0) TimelineKind.RATING else TimelineKind.RERATING
                    TimelineEvent(r.createdAt, kind, r.userId, r.score?.toDouble(), previous)
                }
            }

    private fun comments(
        titleId: Long,
        people: Set<Long>,
        member: Boolean,
    ): List<TimelineEvent> =
        db
            .selectFrom(COMMENT)
            .where(COMMENT.TITLE_ID.eq(titleId), COMMENT.AUTHOR_ID.`in`(people), COMMENT.DELETED_AT.isNull)
            .and(if (member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
            .fetch {
                TimelineEvent(
                    it.createdAt,
                    TimelineKind.COMMENT,
                    it.authorId,
                    commentId = it.id,
                    onUser = it.onUserId,
                )
            }

    private fun watched(
        titleId: Long,
        people: Set<Long>,
    ): List<TimelineEvent> =
        watches.datedOn(titleId, people).map { (user, watch) ->
            TimelineEvent(requireNotNull(watch.at), TimelineKind.WATCH, user, partial = watch.partial.takeIf { it })
        }

    private fun added(
        group: ViewedGroup,
        titleId: Long,
    ): List<TimelineEvent> =
        groupLists.entries(titleId, listOf(group.ref.id)).values.map {
            TimelineEvent(it.addedAt, TimelineKind.ADDED, it.addedBy)
        }

    private fun catalog(titleId: Long): List<TimelineEvent> =
        db
            .selectFrom(FIELD_HISTORY)
            .where(FIELD_HISTORY.TITLE_ID.eq(titleId))
            .fetch {
                TimelineEvent(
                    it.at,
                    TimelineKind.FIELD,
                    field = it.field,
                    from = it.oldValue,
                    to = it.newValue,
                )
            } +
            db
                .selectFrom(SCORE_HISTORY)
                .where(SCORE_HISTORY.TITLE_ID.eq(titleId), SCORE_HISTORY.EPISODE_ID.isNull)
                .fetch { TimelineEvent(it.at, TimelineKind.SCORE, s = it.value.toDouble(), source = it.source) }

    private companion object {
        const val LIMIT = 500
    }
}
