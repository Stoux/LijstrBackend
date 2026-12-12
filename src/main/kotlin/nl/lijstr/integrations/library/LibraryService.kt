package nl.lijstr.integrations.library

import nl.lijstr.integrations.ServerCopy
import nl.lijstr.integrations.ServerLibrary
import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.server.LibraryEntry
import nl.lijstr.integrations.server.ServerLinks
import nl.lijstr.platform.jooq.Tables.LIBRARY_ITEM
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * What each media server has: a full scan nightly (which also drops what's gone) plus webhook
 * deltas. Matched to titles by TMDB id (IMDb as fallback) at read time, so a title added to the
 * catalog later shows its badge without a new scan.
 */
@Service
class LibraryService(
    private val dsl: DSLContext,
    private val connections: ConnectionStore,
) : ServerLibrary {
    /** Replaces the connection's library with [entries]; returns (kept or added, removed). */
    fun replace(
        connection: Connection,
        entries: List<LibraryEntry>,
    ): Pair<Int, Int> {
        val scanStart = now()
        val removed =
            dsl.transactionResult { tx ->
                val db = tx.dsl()
                upsert(db, connection.id, entries, scanStart)
                db
                    .deleteFrom(
                        LIBRARY_ITEM,
                    ).where(LIBRARY_ITEM.CONNECTION_ID.eq(connection.id), LIBRARY_ITEM.SEEN_AT.lt(scanStart))
                    .execute()
            }
        connections.markSynced(connection.id)
        return entries.size to removed
    }

    fun add(
        connection: Connection,
        entries: List<LibraryEntry>,
    ) = upsert(dsl, connection.id, entries, now())

    override fun serverAvailability(
        titleIds: Collection<Long>,
        viewerId: Long,
    ): Map<Long, List<ServerCopy>> {
        val usable =
            if (titleIds.isEmpty()) {
                emptyMap()
            } else {
                connections
                    .usableBy(viewerId)
                    .filter {
                        it.kind.mediaServer
                    }.associateBy { it.id }
            }
        if (usable.isEmpty()) return emptyMap()
        val kindMatches = TITLE.KIND.eq(LIBRARY_ITEM.KIND)
        val idMatches =
            LIBRARY_ITEM.TMDB_ID
                .eq(TITLE.TMDB_ID)
                .or(LIBRARY_ITEM.TMDB_ID.isNull.and(LIBRARY_ITEM.IMDB_ID.eq(TITLE.IMDB_ID)))
        return dsl
            .select(TITLE.ID, LIBRARY_ITEM.CONNECTION_ID, LIBRARY_ITEM.SERVER_ITEM_ID)
            .from(TITLE)
            .join(LIBRARY_ITEM)
            .on(kindMatches.and(idMatches))
            .where(TITLE.ID.`in`(titleIds), LIBRARY_ITEM.CONNECTION_ID.`in`(usable.keys))
            .orderBy(TITLE.ID, LIBRARY_ITEM.CONNECTION_ID)
            .fetch()
            .groupBy({ it.value1()!! }, { r ->
                val c = usable.getValue(r.value2()!!)
                ServerCopy(
                    c.id,
                    c.name,
                    c.kind.db,
                    c.ownerId,
                    ServerLinks.item(c.kind, c.baseUrl, c.settings.serverId, r.value3()!!),
                )
            })
            .mapValues { (_, copies) -> copies.distinctBy { it.connectionId } }
    }

    private fun upsert(
        db: DSLContext,
        connectionId: Long,
        entries: List<LibraryEntry>,
        seenAt: OffsetDateTime,
    ) {
        entries.filterNot { it.ids.empty }.chunked(BATCH).forEach { chunk ->
            chunk
                .fold(
                    db.insertInto(
                        LIBRARY_ITEM,
                        LIBRARY_ITEM.CONNECTION_ID,
                        LIBRARY_ITEM.SERVER_ITEM_ID,
                        LIBRARY_ITEM.KIND,
                        LIBRARY_ITEM.TMDB_ID,
                        LIBRARY_ITEM.IMDB_ID,
                        LIBRARY_ITEM.ADDED_AT,
                        LIBRARY_ITEM.SEEN_AT,
                    ),
                ) { q, e ->
                    q.values(
                        connectionId,
                        e.serverItemId,
                        if (e.show) "show" else "movie",
                        e.ids.tmdb?.toInt(),
                        e.ids.imdb,
                        e.addedAt?.atOffset(ZoneOffset.UTC),
                        seenAt,
                    )
                }.onConflict(LIBRARY_ITEM.CONNECTION_ID, LIBRARY_ITEM.SERVER_ITEM_ID)
                .doUpdate()
                .set(LIBRARY_ITEM.TMDB_ID, DSL.excluded(LIBRARY_ITEM.TMDB_ID))
                .set(LIBRARY_ITEM.IMDB_ID, DSL.excluded(LIBRARY_ITEM.IMDB_ID))
                .set(LIBRARY_ITEM.SEEN_AT, DSL.excluded(LIBRARY_ITEM.SEEN_AT))
                .execute()
        }
    }

    private fun now() = OffsetDateTime.now(ZoneOffset.UTC)

    private companion object {
        const val BATCH = 500
    }
}
