package nl.lijstr.social.activity

import nl.lijstr.groups.GroupTitleAdded
import nl.lijstr.groups.MemberJoined
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.lists.ListItemAdded
import nl.lijstr.opinions.CommentPosted
import nl.lijstr.opinions.EpisodesWatched
import nl.lijstr.opinions.RatingSaved
import nl.lijstr.opinions.ShowStatusChanged
import nl.lijstr.opinions.TitleRewatched
import nl.lijstr.opinions.WishAdded
import nl.lijstr.platform.jooq.Tables.ACTIVITY
import nl.lijstr.platform.jooq.tables.records.ActivityRecord
import nl.lijstr.social.calculation.Bundling
import nl.lijstr.social.live.FeedPing
import nl.lijstr.social.live.Live
import nl.lijstr.social.safely
import org.jooq.DSLContext
import org.jooq.JSONB
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Turns what other modules announce into `activity` rows. Runs after their commit in its own
 * transaction, so the feed never shows a write that rolled back and a failure here is only logged.
 * Who may see a row is decided when the feed is read.
 */
@Component
class ActivityWriter(
    private val db: DSLContext,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val live: Live,
    private val json: JsonMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: RatingSaved) =
        safely("rating") {
            val kind =
                when {
                    event.season != null -> Bundling.SEASON_RATING
                    event.review -> REVIEW
                    else -> Bundling.RATING
                }
            val existing = db.selectFrom(ACTIVITY).where(ACTIVITY.RATING_ID.eq(event.ratingId)).fetchOne()
            when {
                // An edit in place keeps its moment; a review added to a score turns the line into a review.
                existing != null -> {
                    existing.apply { this.kind = kind }.store()
                }

                event.fresh -> {
                    write(event.userId, kind, event.titleId) {
                        ratingId = event.ratingId
                        payload = event.season?.let { payload(mapOf("season" to it)) }
                    }
                }
            }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: CommentPosted) =
        safely("comment") {
            if (!event.new) return@safely
            val kind =
                when {
                    event.parentAuthorId != null -> REPLY
                    event.episodeId != null -> EPISODE_COMMENT
                    else -> COMMENT
                }
            write(event.authorId, kind, event.titleId) {
                commentId = event.commentId
                episodeId = event.episodeId
            }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: EpisodesWatched) =
        safely("episodes") {
            // A rewatch is one line per show, not every episode again.
            if (event.rewatch) return@safely once(event.userId, REWATCH, event.titleId)
            event.episodeIds.forEach { write(event.userId, Bundling.EPISODE, event.titleId) { episodeId = it } }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: TitleRewatched) = safely("rewatch") { once(event.userId, REWATCH, event.titleId) }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: ShowStatusChanged) =
        safely("show status") { once(event.userId, "show_${event.change}", event.titleId) }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: WishAdded) = safely("wish") { once(event.userId, WISH, event.titleId) }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: GroupTitleAdded) =
        safely("group title") { write(event.userId, GROUP_TITLE_ADDED, event.titleId) { groupId = event.groupId } }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: MemberJoined) =
        safely("member") { write(event.userId, MEMBER_JOINED, null) { groupId = event.groupId } }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: ListItemAdded) =
        safely("list item") {
            // A group's list is group news; a personal list shows like the owner's other title rows.
            write(event.userId, LIST_ITEM_ADDED, event.titleId) {
                listId = event.listId
                groupId = event.groupId
                payload = payload(mapOf("listName" to event.listName))
            }
        }

    /** Skips a repeat of the same thing by the same person within a week (wish toggled on and off). */
    private fun once(
        actor: Long,
        kind: String,
        titleId: Long,
    ) {
        val recent =
            db.fetchExists(
                ACTIVITY,
                ACTIVITY.ACTOR_ID.eq(actor),
                ACTIVITY.KIND.eq(kind),
                ACTIVITY.TITLE_ID.eq(titleId),
                ACTIVITY.AT.gt(OffsetDateTime.now(clock).minus(REPEAT_WINDOW)),
            )
        if (!recent) write(actor, kind, titleId) {}
    }

    private fun write(
        actor: Long,
        kind: String,
        titleId: Long?,
        fill: ActivityRecord.() -> Unit,
    ) {
        val record =
            db.newRecord(ACTIVITY).apply {
                actorId = actor
                this.kind = kind
                this.titleId = titleId
                at = OffsetDateTime.now(clock)
                fill()
                store()
            }
        ping(record)
    }

    private fun ping(record: ActivityRecord) {
        val scope =
            record.groupId?.let { id -> groups.groupsOf(record.actorId).filter { it.id == id } }
                ?: groups.groupsOf(record.actorId)
        scope.forEach { group ->
            val members = visibility.listedMembers(group.id, member = true) - record.actorId
            live.feed(members, FeedPing(group.slug, record.id))
        }
    }

    private fun payload(values: Map<String, Any>) = JSONB.valueOf(json.writeValueAsString(values))

    private fun safely(
        what: String,
        block: () -> Unit,
    ) = log.safely("$what activity", block)

    companion object {
        const val REVIEW = "review"
        const val COMMENT = "comment"
        const val EPISODE_COMMENT = "episode_comment"
        const val REPLY = "reply"
        const val WISH = "wish"
        const val GROUP_TITLE_ADDED = "group_title_added"
        const val LIST_ITEM_ADDED = "list_item_added"
        const val REWATCH = "rewatch"
        const val MEMBER_JOINED = "member_joined"
        private val REPEAT_WINDOW: Duration = Duration.ofDays(7)
    }
}
