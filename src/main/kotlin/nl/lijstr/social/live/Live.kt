package nl.lijstr.social.live

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.LiveSessions
import nl.lijstr.identity.SessionsEnded
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.sse.SseHub
import org.springframework.context.event.EventListener
import org.springframework.http.MediaType
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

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

/**
 * The one-per-tab user stream: state events only, so a reconnect just gets the current badge.
 * A stream lives as long as the login it was opened with: closed when that session ends
 * (logout, deactivation, Settings), checked again before each send and by a sweep for expiry.
 */
@Service
class Live(
    private val hub: SseHub,
    private val sessions: LiveSessions,
) {
    /** Per user, each open stream with the login session it belongs to. */
    private val streams = ConcurrentHashMap<Long, ConcurrentHashMap<SseEmitter, String>>()

    fun subscribe(
        userId: Long,
        sessionId: String,
        badge: Badge,
    ): SseEmitter {
        val self = AtomicReference<SseEmitter>()
        val emitter = hub.subscribe(topic(userId)) { self.get()?.let { forget(userId, it) } }
        self.set(emitter)
        streams.computeIfAbsent(userId) { ConcurrentHashMap() }[emitter] = sessionId
        hub.publish(topic(userId), BADGE, badge)
        return emitter
    }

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

    @EventListener
    fun on(event: SessionsEnded) = prune(event.userId)

    /** Catches sessions that simply expired. */
    @Scheduled(fixedDelayString = "\${lijstr.sse.session-check:PT1M}")
    fun sweep() {
        streams.keys.forEach(::prune)
    }

    /** Whether [userId] has a stream left once those of ended sessions are closed. */
    private fun listening(userId: Long): Boolean {
        if (hub.subscribers(topic(userId)) == 0) return false
        prune(userId)
        return hub.subscribers(topic(userId)) > 0
    }

    private fun prune(userId: Long) {
        val open = streams[userId] ?: return
        val alive = sessions.alive(userId)
        open.filterValues { it !in alive }.keys.forEach { hub.close(topic(userId), it) }
    }

    private fun forget(
        userId: Long,
        emitter: SseEmitter,
    ) {
        streams.computeIfPresent(userId) { _, open ->
            open.remove(emitter)
            open.takeIf { it.isNotEmpty() }
        }
    }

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
        summary =
            "One per tab: `badge {inbox, sections}` now and on change, `feed {group, id}` on new activity; " +
                "ends with the login",
    )
    fun stream(request: HttpServletRequest): SseEmitter {
        val userId = currentUsers.require().id
        val session = request.getSession(false)?.id ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        return live.subscribe(userId, session, badges.badge(userId))
    }
}
