package nl.lijstr.opinions.comment

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.CommentPosted
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.opinions.requireTitle
import nl.lijstr.opinions.series.ShowCatalogReads
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.tables.records.CommentRecord
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Comment(
    val id: Long,
    val author: UserRef,
    /** Null once deleted; the stub stays so replies keep their place. */
    val bodyMd: String?,
    val spoiler: Boolean,
    val visibility: String,
    val parentId: Long?,
    /** The rating version this reply answered, for "Eerdere rating" grouping. */
    val ratingId: Long?,
    val createdAt: OffsetDateTime,
    val editedAt: OffsetDateTime?,
    val deleted: Boolean,
    /** Hidden by an admin: the body only goes to admins. */
    val hidden: Boolean = false,
    val reactions: List<Reaction> = emptyList(),
    val mentions: List<UserRef> = emptyList(),
)

/** Whose thread: a person's entry on the title, or the title's discussion. */
sealed interface Thread {
    /** [season] set: the replies on their review of that season of a show. */
    data class Person(
        val userId: Long,
        val season: Int? = null,
    ) : Thread

    data object Discussion : Thread

    /** An episode's talk, with one level of replies like the discussion. */
    data class Episode(
        val episodeId: Long,
    ) : Thread
}

data class NewComment(
    val bodyMd: String,
    val spoiler: Boolean,
    val visibility: String,
    val thread: Thread,
    val parentId: Long?,
)

/**
 * Replies on a person's entry per title (one flat thread, also without a rating) and the title
 * discussion with one level of replies. Only people the viewer may see in the group show.
 */
@Service
class Comments(
    private val db: DSLContext,
    private val catalog: Catalog,
    private val shows: ShowCatalogReads,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
    private val coMembers: UserGroupsLookup,
    private val feedback: Feedback,
    private val audit: AuditLog,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    /** [admin]: hidden comments keep their body. */
    fun thread(
        viewer: Long?,
        group: ViewedGroup,
        titleId: Long,
        thread: Thread,
        admin: Boolean = false,
    ): List<Comment> {
        val visible = visibility.historyOwners(viewer, kindOf(titleId), group.ref.id)
        if (thread is Thread.Person && thread.userId !in visible) throw ApiException(ErrorCode.NOT_FOUND)
        val records =
            db
                .selectFrom(COMMENT)
                .where(COMMENT.TITLE_ID.eq(titleId), where(titleId, thread), COMMENT.AUTHOR_ID.`in`(visible))
                .and(if (group.member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
                .orderBy(COMMENT.CREATED_AT, COMMENT.ID)
                .fetch()
        val refs = users.refs(records.map { it.authorId }.toSet()).associateBy { it.id }
        val ids = records.map { it.id }
        val reactions = feedback.reactions(FeedbackTarget.COMMENT, ids, viewer)
        // Only people the viewer gets to see in this group; the rest stays plain "@name" text.
        val shown = visibility.visibleMembers(viewer, group.ref.id) + setOfNotNull(viewer)
        val mentions =
            feedback.mentions(FeedbackTarget.COMMENT, ids).mapValues { (_, people) -> people.filter { it.id in shown } }
        return records.mapNotNull { record ->
            refs[record.authorId]?.let {
                record
                    .toComment(
                        it,
                        admin,
                    ).copy(reactions = reactions[record.id].orEmpty(), mentions = mentions[record.id].orEmpty())
            }
        }
    }

    /** Admin: hide a comment from everyone else (or show it again); the author keeps no say. */
    fun hide(
        adminId: Long,
        id: Long,
        hidden: Boolean,
    ) {
        val record =
            db.selectFrom(COMMENT).where(COMMENT.ID.eq(id)).fetchOne() ?: throw ApiException(ErrorCode.NOT_FOUND)
        if ((record.hiddenAt != null) == hidden) return
        record.hiddenAt = if (hidden) OffsetDateTime.now(clock) else null
        record.hiddenBy = if (hidden) adminId else null
        record.store()
        audit.record(
            adminId,
            if (hidden) "comment.hide" else "comment.unhide",
            AuditTarget("comment", id),
            after = mapOf("titleId" to record.titleId, "authorId" to record.authorId),
        )
        events.publishEvent(OpinionChanged(record.authorId, record.titleId))
    }

    fun post(
        author: Long,
        titleId: Long,
        comment: NewComment,
    ): Comment {
        catalog.requireTitle(titleId)
        val thread = comment.thread
        val ratingId =
            when (thread) {
                is Thread.Person -> {
                    requirePerson(author, thread.userId)
                    latestRating(thread.userId, titleId, seasonId(titleId, thread.season))
                }

                Thread.Discussion -> {
                    null
                }

                is Thread.Episode -> {
                    if (shows.episode(thread.episodeId)?.titleId != titleId) throw ApiException(ErrorCode.NOT_FOUND)
                    null
                }
            }
        comment.parentId?.let { requireParent(it, titleId, thread) }
        val record =
            db.newRecord(COMMENT).apply {
                authorId = author
                this.titleId = titleId
                onUserId = (thread as? Thread.Person)?.userId
                seasonId = (thread as? Thread.Person)?.let { seasonId(titleId, it.season) }
                episodeId = (thread as? Thread.Episode)?.episodeId
                this.ratingId = ratingId
                parentId = comment.parentId
                bodyMd = comment.bodyMd.trim()
                spoiler = comment.spoiler
                visibility = comment.visibility
                createdAt = OffsetDateTime.now(clock)
                store()
            }
        val mentioned = feedback.mention(author, FeedbackTarget.COMMENT, record.id, record.bodyMd)
        val parentAuthor =
            comment.parentId?.let {
                db
                    .select(COMMENT.AUTHOR_ID)
                    .from(COMMENT)
                    .where(COMMENT.ID.eq(it))
                    .fetchOne(COMMENT.AUTHOR_ID)
            }
        events.publishEvent(
            CommentPosted(
                record.id,
                author,
                titleId,
                record.episodeId,
                record.onUserId,
                parentAuthor,
                mentioned,
                new = true,
            ),
        )
        events.publishEvent(OpinionChanged(author, titleId))
        return record.toComment(users.refs(listOf(author)).single())
    }

    fun edit(
        author: Long,
        id: Long,
        bodyMd: String,
        spoiler: Boolean,
    ): Comment {
        val record = own(author, id)
        record.bodyMd = bodyMd.trim()
        record.spoiler = spoiler
        record.editedAt = OffsetDateTime.now(clock)
        record.store()
        val mentioned = feedback.mention(author, FeedbackTarget.COMMENT, record.id, record.bodyMd)
        if (mentioned.isNotEmpty()) {
            events.publishEvent(
                CommentPosted(
                    record.id,
                    author,
                    record.titleId,
                    record.episodeId,
                    record.onUserId,
                    null,
                    mentioned,
                    new = false,
                ),
            )
        }
        events.publishEvent(OpinionChanged(author, record.titleId))
        return record.toComment(users.refs(listOf(author)).single())
    }

    fun delete(
        author: Long,
        id: Long,
    ) {
        val record = own(author, id)
        record.deletedAt = OffsetDateTime.now(clock)
        record.store()
        events.publishEvent(OpinionChanged(author, record.titleId))
    }

    private fun own(
        author: Long,
        id: Long,
    ): CommentRecord =
        db
            .selectFrom(
                COMMENT,
            ).where(COMMENT.ID.eq(id), COMMENT.AUTHOR_ID.eq(author), COMMENT.DELETED_AT.isNull)
            .fetchOne()
            ?: throw ApiException(ErrorCode.NOT_FOUND)

    // You reply on your own entry or on someone you share a group with.
    private fun requirePerson(
        author: Long,
        person: Long,
    ) {
        if (person != author && person !in coMembers.coMemberIds(author)) throw ApiException(ErrorCode.NOT_FOUND)
    }

    private fun requireParent(
        parentId: Long,
        titleId: Long,
        thread: Thread,
    ) {
        val ok =
            thread !is Thread.Person &&
                db.fetchExists(
                    COMMENT,
                    COMMENT.ID.eq(parentId),
                    COMMENT.TITLE_ID.eq(titleId),
                    COMMENT.PARENT_ID.isNull,
                    where(titleId, thread),
                )
        if (!ok) throw ApiException(ErrorCode.BAD_REQUEST, "Replies go one level deep, in the discussion", "bad_parent")
    }

    private fun latestRating(
        userId: Long,
        titleId: Long,
        seasonId: Long?,
    ): Long? =
        db
            .select(RATING.ID)
            .from(RATING)
            .where(
                RATING.USER_ID.eq(userId),
                RATING.TITLE_ID.eq(titleId),
                if (seasonId == null) RATING.SEASON_ID.isNull else RATING.SEASON_ID.eq(seasonId),
                RATING.LATEST.isTrue,
            ).fetchOne(RATING.ID)

    private fun seasonId(
        titleId: Long,
        season: Int?,
    ): Long? =
        season?.let { n ->
            shows
                .seasonNumbers(listOf(titleId))
                .entries
                .firstOrNull { it.value.second == n }
                ?.key
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        }

    private fun where(
        titleId: Long,
        thread: Thread,
    ): Condition =
        when (thread) {
            is Thread.Person -> {
                val seasonId = seasonId(titleId, thread.season)
                COMMENT.ON_USER_ID
                    .eq(thread.userId)
                    .and(if (seasonId == null) COMMENT.SEASON_ID.isNull else COMMENT.SEASON_ID.eq(seasonId))
            }

            Thread.Discussion -> {
                COMMENT.ON_USER_ID.isNull
                    .and(COMMENT.SEASON_ID.isNull)
                    .and(COMMENT.EPISODE_ID.isNull)
            }

            is Thread.Episode -> {
                COMMENT.EPISODE_ID.eq(thread.episodeId).and(COMMENT.ON_USER_ID.isNull)
            }
        }

    private fun kindOf(titleId: Long): ContentKind =
        if (catalog.listMeta(listOf(titleId), Lang.EN).titles[titleId]?.kind ==
            TitleKind.SHOW
        ) {
            ContentKind.SHOWS
        } else {
            ContentKind.MOVIES
        }

    private fun CommentRecord.toComment(
        author: UserRef,
        admin: Boolean = false,
    ): Comment {
        val gone = deletedAt != null
        val hidden = hiddenAt != null
        return Comment(
            id,
            author,
            if (gone || (hidden && !admin)) null else bodyMd,
            spoiler,
            visibility,
            parentId,
            ratingId,
            createdAt,
            editedAt,
            gone,
            hidden,
        )
    }
}
