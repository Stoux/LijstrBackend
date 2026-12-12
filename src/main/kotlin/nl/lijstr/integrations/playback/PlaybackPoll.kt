package nl.lijstr.integrations.playback

import nl.lijstr.integrations.connection.AccountStore
import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.Servers
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneOffset

/**
 * The fallback for servers without (working) webhooks: every 10 minutes, the finished plays of the
 * mapped users since the last poll. Webhook plays are recorded too, so nothing doubles up.
 */
@Service
class PlaybackPoll(
    private val connections: ConnectionStore,
    private val accounts: AccountStore,
    private val servers: Servers,
    private val playback: PlaybackService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun pollAll(): PlaybackOutcome =
        listOf(
            ConnectionKind.JELLYFIN,
            ConnectionKind.PLEX,
        ).flatMap(connections::ofKind).fold(PlaybackOutcome()) { total, c ->
            total +
                runCatching { poll(c) }
                    .onFailure { e ->
                        if (e is Error) throw e
                        log.warn("Playback poll of connection {} failed: {}", c.id, e.message)
                    }.getOrDefault(PlaybackOutcome())
        }

    fun poll(connection: Connection): PlaybackOutcome {
        val mapped = accounts.confirmed(connection.ownerId, connection.kind)
        val started = Instant.now()
        if (mapped.isEmpty()) {
            connections.markPolled(connection.id, started.atOffset(ZoneOffset.UTC))
            return PlaybackOutcome()
        }
        val since = connection.polledAt?.toInstant() ?: started
        val server = servers.media(connection.kind, connection.baseUrl, connections.apiKey(connection.id))
        val plays = server.playedSince(since, mapped.keys)
        val outcome = playback.record(connection, plays)
        // The newest play seen, so a slow server's late entries aren't skipped next time.
        val next = plays.maxOfOrNull { it.playedAt }?.coerceAtLeast(since) ?: since
        connections.markPolled(connection.id, next.coerceAtMost(started).atOffset(ZoneOffset.UTC))
        connections.markOk(connection.id)
        return outcome
    }
}
