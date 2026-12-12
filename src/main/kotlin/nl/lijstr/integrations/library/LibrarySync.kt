package nl.lijstr.integrations.library

import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.Servers
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.LIBRARY_ITEM
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/** Full library scans: nightly for every media server, or on demand from the edit page. */
@Service
class LibrarySync(
    private val dsl: DSLContext,
    private val connections: ConnectionStore,
    private val servers: Servers,
    private val library: LibraryService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun sync(connection: Connection): Pair<Int, Int> {
        if (!connection.kind.mediaServer) throw ApiException(ErrorCode.BAD_REQUEST, "Seerr has no library")
        val entries = servers.media(connection.kind, connection.baseUrl, connections.apiKey(connection.id)).library()
        connections.markOk(connection.id)
        return library.replace(connection, entries)
    }

    /** One unreachable server doesn't stop the others; it keeps yesterday's library. */
    fun syncAll(): Map<String, Any> {
        var ok = 0
        var failed = 0
        var items = 0
        var removed = 0
        listOf(ConnectionKind.JELLYFIN, ConnectionKind.PLEX).flatMap(connections::ofKind).forEach { c ->
            runCatching { sync(c) }
                .onSuccess { (i, r) ->
                    ok++
                    items += i
                    removed += r
                }.onFailure { e ->
                    if (e is Error) throw e
                    failed++
                    log.warn("Library sync of connection {} failed: {}", c.id, e.message)
                }
        }
        return mapOf("connections" to ok, "failed" to failed, "items" to items, "removed" to removed)
    }

    fun count(connectionId: Long): Int = dsl.fetchCount(LIBRARY_ITEM, LIBRARY_ITEM.CONNECTION_ID.eq(connectionId))
}
