package nl.lijstr.integrations.webhook

import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.library.LibraryService
import nl.lijstr.integrations.playback.PlaybackService
import nl.lijstr.integrations.secret.WebhookTokens
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.LibraryEntry
import nl.lijstr.integrations.server.ServerHttp
import nl.lijstr.integrations.server.Servers
import nl.lijstr.integrations.server.withShowIds
import nl.lijstr.platform.jooq.Tables.WEBHOOK_EVENT
import org.jooq.DSLContext
import org.jooq.JSONB
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.JsonNode
import java.time.Instant

/**
 * Inbound server webhooks. Every event is logged raw in `webhook_event` (14 days) first; a failing
 * one keeps its error there and still answers OK, so a server doesn't retry into a storm.
 */
@Service
class WebhookService(
    private val dsl: DSLContext,
    private val connections: ConnectionStore,
    private val servers: Servers,
    private val playback: PlaybackService,
    private val library: LibraryService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The connection a webhook URL's token belongs to; null for an unknown one. */
    fun connection(token: String): Connection? = connections.byWebhookToken(WebhookTokens.hash(token))

    fun receive(
        connection: Connection,
        payload: String,
    ) {
        connections.markEvent(connection.id)
        val json = runCatching { ServerHttp.MAPPER.readTree(payload) }.getOrNull()
        if (json == null || !json.isObject) {
            store(connection.id, "invalid", "{}", false, "Not a JSON object")
        } else {
            process(connection, json, payload)
        }
    }

    private fun process(
        connection: Connection,
        json: JsonNode,
        payload: String,
    ) {
        val event =
            when (connection.kind) {
                ConnectionKind.JELLYFIN -> JellyfinWebhook.parse(json, Instant.now())
                ConnectionKind.PLEX -> PlexWebhook.parse(json, Instant.now())
                ConnectionKind.SEERR -> WebhookEvent.Ignored("seerr")
            }
        val error = runCatching { handle(connection, event) }.exceptionOrNull()
        if (error is Error) throw error
        error?.let { log.warn("Webhook {} on connection {} failed", event.kind, connection.id, it) }
        store(connection.id, event.kind, payload, event !is WebhookEvent.Ignored && error == null, error?.message)
    }

    private fun handle(
        connection: Connection,
        event: WebhookEvent,
    ) {
        when (event) {
            is WebhookEvent.Played -> played(connection, event)
            is WebhookEvent.Added -> added(connection, event)
            is WebhookEvent.Ignored -> Unit
        }
    }

    private fun played(
        connection: Connection,
        event: WebhookEvent.Played,
    ) {
        playback.record(connection, listOf(server(connection).withShowIds(event.play)))
    }

    /** An episode only names its show; the show is what goes on the library list. */
    private fun added(
        connection: Connection,
        event: WebhookEvent.Added,
    ) {
        val entry =
            event.entry ?: event.showServerId?.let { show ->
                LibraryEntry(show, true, server(connection).itemIds(show), Instant.now())
            }
        entry?.let { library.add(connection, listOf(it)) }
    }

    private fun server(connection: Connection) =
        servers.media(connection.kind, connection.baseUrl, connections.apiKey(connection.id))

    private fun store(
        connectionId: Long,
        kind: String,
        payload: String,
        handled: Boolean,
        error: String?,
    ) {
        dsl
            .insertInto(WEBHOOK_EVENT)
            .set(WEBHOOK_EVENT.CONNECTION_ID, connectionId)
            .set(WEBHOOK_EVENT.KIND, kind)
            .set(WEBHOOK_EVENT.PAYLOAD, JSONB.valueOf(payload.ifBlank { "{}" }))
            .set(WEBHOOK_EVENT.HANDLED, handled)
            .set(WEBHOOK_EVENT.ERROR, error)
            .execute()
    }
}
