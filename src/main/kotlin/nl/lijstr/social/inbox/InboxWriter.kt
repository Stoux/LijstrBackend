package nl.lijstr.social.inbox

import nl.lijstr.groups.GroupTitleAdded
import nl.lijstr.groups.MemberJoined
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.integrations.PlaybackSuggested
import nl.lijstr.opinions.BehindNudge
import nl.lijstr.opinions.CommentPosted
import nl.lijstr.opinions.RatingSaved
import nl.lijstr.opinions.ReactionAdded
import nl.lijstr.opinions.SeriesNudge
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.safely
import nl.lijstr.stats.YirSnapshotReady
import nl.lijstr.watching.WatchedWith
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** What lands in someone's inbox, after the write it's about committed; failures are only logged. */
@Component
class InboxWriter(
    private val notifier: Notifier,
    private val visibility: VisibilityService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: CommentPosted) =
        safely("comment") {
            val ref =
                mapOf("commentId" to event.commentId, "onUserId" to event.onUserId, "episodeId" to event.episodeId)
            // A reply reaches whoever it answers and whose review the thread is under, once each.
            val replied =
                if (event.new) setOfNotNull(event.parentAuthorId, event.onUserId) - event.authorId else emptySet()
            replied.forEach {
                val thread = "${event.titleId}:${event.onUserId ?: "d"}:${event.episodeId ?: "-"}"
                notifier.notify(Notice(it, InboxKind.REPLY, event.authorId, event.titleId, ref, "reply:$thread"))
            }
            (event.mentioned - replied - event.authorId).forEach {
                notifier.notify(Notice(it, InboxKind.MENTION, event.authorId, event.titleId, ref))
            }
        }

    /** @name in a review; taken back and written again, it stays one line. */
    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: RatingSaved) =
        safely("review mention") {
            val ref = mapOf("ratingId" to event.ratingId, "season" to event.season)
            val key = "mention:${event.titleId}:${event.season ?: "-"}:${event.userId}"
            (event.mentioned - event.userId).forEach {
                notifier.notify(Notice(it, InboxKind.MENTION, event.userId, event.titleId, ref, key))
            }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: ReactionAdded) =
        safely("reaction") {
            val owner = event.ownerId?.takeIf { it != event.userId } ?: return@safely
            val ref = mapOf("target" to event.target, "targetId" to event.targetId, "emoji" to event.emoji)
            notifier.notify(
                Notice(
                    owner,
                    InboxKind.REACTION,
                    event.userId,
                    event.titleId,
                    ref,
                    "reaction:${event.target}:${event.targetId}",
                ),
            )
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: WatchedWith) =
        safely("watched with") {
            notifier.notify(
                Notice(
                    event.userId,
                    InboxKind.WATCHED_WITH,
                    event.fromUserId,
                    event.titleId,
                    mapOf(
                        "suggestionId" to event.suggestionId,
                        "at" to event.at?.toString(),
                        "precision" to event.precision.code,
                        "whereKind" to event.whereKind,
                        "reason" to event.reason,
                    ),
                ),
            )
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: GroupTitleAdded) =
        safely("group title") {
            val ref = mapOf("groupId" to event.groupId)
            others(event.groupId, event.userId).forEach {
                notifier.notify(
                    Notice(
                        it,
                        InboxKind.GROUP_TITLE_ADDED,
                        event.userId,
                        event.titleId,
                        ref,
                        "gta:${event.groupId}:${today()}",
                    ),
                )
            }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: MemberJoined) =
        safely("member") {
            val ref = mapOf("groupId" to event.groupId)
            others(event.groupId, event.userId).forEach {
                notifier.notify(
                    Notice(it, InboxKind.GROUP_MEMBER, event.userId, null, ref, "member:${event.groupId}:${today()}"),
                )
            }
        }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: PlaybackSuggested) =
        safely("playback") {
            val ref =
                mapOf(
                    "suggestionId" to event.suggestionId,
                    "episodeIds" to event.episodeIds,
                    "episodeId" to event.episodeIds.firstOrNull(),
                )
            notifier.notify(
                Notice(
                    event.userId,
                    InboxKind.PLAYBACK,
                    null,
                    event.titleId,
                    ref,
                    "playback:${event.suggestionId}",
                    once = true,
                ),
            )
        }

    /** Stats' nightly run wrote a first Year in Review: the person's own, or their group's. */
    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun on(event: YirSnapshotReady) =
        safely("year in review") {
            val people =
                event.userId?.let(::setOf)
                    ?: event.groupId?.let { visibility.listedMembers(it, member = true) }.orEmpty()
            val key = event.groupId?.let { "yir:${event.year}:group:$it" } ?: "yir:${event.year}"
            val ref = mapOf("year" to event.year, "groupId" to event.groupId)
            people.forEach { notifier.notify(Notice(it, InboxKind.YIR_READY, null, null, ref, key, once = true)) }
        }

    @EventListener
    fun on(event: SeriesNudge) =
        safely("series nudge") {
            val kind = InboxKind.of(event.kind) ?: return@safely
            val ref = mapOf("episodeId" to event.episodeId, "season" to event.season)
            notifier.notify(Notice(event.userId, kind, null, event.titleId, ref, event.key, once = true))
        }

    @EventListener
    fun on(event: BehindNudge) =
        safely("behind") {
            val ref = mapOf("open" to event.open, "titleIds" to event.titleIds)
            notifier.notify(Notice(event.userId, InboxKind.BEHIND, null, null, ref, event.key, once = true))
        }

    private fun others(
        groupId: Long,
        actor: Long,
    ) = visibility.listedMembers(groupId, member = true) - actor

    private fun today() = LocalDate.now(clock.withZone(AMSTERDAM))

    private fun safely(
        what: String,
        block: () -> Unit,
    ) = log.safely("$what notice", block)

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
