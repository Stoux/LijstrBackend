package nl.lijstr.social.live

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.platform.sse.SseHub
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/** Unread inbox items, in all and per section. */
data class Badge(
    val inbox: Int,
    val sections: Map<String, Int>,
)

/** Something new in one of your groups' feeds; the client refetches. */
data class FeedPing(
    val group: String,
    val id: Long,
)

/** Where the badge comes from; the inbox implements it. */
fun interface BadgeSource {
    fun badge(userId: Long): Badge
}

/** The one-per-tab user stream: state events only, so a reconnect just gets the current badge. */
@Service
class Live(
    private val hub: SseHub,
) {
    fun subscribe(
        userId: Long,
        badge: Badge,
    ): SseEmitter = hub.subscribe(topic(userId), BADGE, badge)

    fun badge(
        userId: Long,
        badge: () -> Badge,
    ) {
        if (listening(userId)) hub.publish(topic(userId), BADGE, badge())
    }

    fun feed(
        userIds: Collection<Long>,
        ping: FeedPing,
    ) {
        userIds.filter(::listening).forEach { hub.publish(topic(it), FEED, ping) }
    }

    private fun listening(userId: Long) = hub.subscribers(topic(userId)) > 0

    private fun topic(userId: Long) = "user:$userId"

    private companion object {
        const val BADGE = "badge"
        const val FEED = "feed"
    }
}

@RestController
@Tag(name = "me")
class LiveController(
    private val live: Live,
    private val badges: BadgeSource,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/me/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    @Operation(
        operationId = "myStream",
        summary = "One per tab: `badge {inbox, sections}` now and on change, `feed {group, id}` on new activity",
    )
    fun stream(): SseEmitter {
        val userId = currentUsers.require().id
        return live.subscribe(userId, badges.badge(userId))
    }
}
