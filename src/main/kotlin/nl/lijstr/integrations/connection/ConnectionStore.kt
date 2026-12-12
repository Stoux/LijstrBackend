package nl.lijstr.integrations.connection

import nl.lijstr.integrations.secret.SecretBox
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.SeerrDefaults
import nl.lijstr.integrations.server.ServerHttp
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.CONNECTION_ACCESS
import nl.lijstr.platform.jooq.tables.records.ConnectionRecord
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Component
import tools.jackson.module.kotlin.readValue
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Kind-specific settings, stored as JSON. */
data class ConnectionSettings(
    /** Jellyfin server id / Plex machine id, for links to the item. */
    val serverId: String? = null,
    /** Seerr request defaults. */
    val movieDefaults: SeerrDefaults? = null,
    val showDefaults: SeerrDefaults? = null,
)

data class Connection(
    val id: Long,
    val ownerId: Long,
    val kind: ConnectionKind,
    val name: String,
    val baseUrl: String,
    val autoLog: Boolean,
    val settings: ConnectionSettings,
    val hasWebhook: Boolean,
    val polledAt: OffsetDateTime?,
    val lastSyncAt: OffsetDateTime?,
    val lastOkAt: OffsetDateTime?,
    val lastEventAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
)

data class NewConnection(
    val ownerId: Long,
    val kind: ConnectionKind,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val webhookTokenHash: ByteArray?,
    val settings: ConnectionSettings,
)

@Component
class ConnectionStore(
    private val dsl: DSLContext,
    private val secrets: SecretBox,
) {
    fun find(id: Long): Connection? =
        dsl
            .selectFrom(CONNECTION)
            .where(CONNECTION.ID.eq(id))
            .fetchOne()
            ?.toConnection()

    fun ofOwner(ownerId: Long): List<Connection> =
        dsl.selectFrom(CONNECTION).where(CONNECTION.OWNER_ID.eq(ownerId)).orderBy(CONNECTION.ID).fetch().map {
            it.toConnection()
        }

    fun ofKind(kind: ConnectionKind): List<Connection> =
        dsl
            .selectFrom(
                CONNECTION,
            ).where(CONNECTION.KIND.eq(kind.db))
            .orderBy(CONNECTION.ID)
            .fetch()
            .map { it.toConnection() }

    fun byWebhookToken(hash: ByteArray): Connection? =
        dsl
            .selectFrom(CONNECTION)
            .where(CONNECTION.WEBHOOK_TOKEN_HASH.eq(hash))
            .fetchOne()
            ?.toConnection()

    /** Connections [userId] may use: their own and those they're on the access list of. */
    fun usableBy(
        userId: Long,
        kind: ConnectionKind? = null,
    ): List<Connection> {
        val onList =
            dsl
                .select(
                    CONNECTION_ACCESS.CONNECTION_ID,
                ).from(CONNECTION_ACCESS)
                .where(CONNECTION_ACCESS.USER_ID.eq(userId))
        return dsl
            .selectFrom(CONNECTION)
            .where(CONNECTION.OWNER_ID.eq(userId).or(CONNECTION.ID.`in`(onList)))
            .and(
                kind?.let { CONNECTION.KIND.eq(it.db) } ?: org.jooq.impl.DSL
                    .noCondition(),
            ).orderBy(CONNECTION.ID)
            .fetch()
            .map { it.toConnection() }
    }

    fun apiKey(id: Long): String =
        secrets.decrypt(
            dsl
                .select(CONNECTION.API_KEY_ENC)
                .from(CONNECTION)
                .where(CONNECTION.ID.eq(id))
                .fetchSingle()
                .value1()!!,
        )

    fun insert(c: NewConnection): Long =
        dsl
            .insertInto(CONNECTION)
            .set(CONNECTION.OWNER_ID, c.ownerId)
            .set(CONNECTION.KIND, c.kind.db)
            .set(CONNECTION.NAME, c.name)
            .set(CONNECTION.BASE_URL, ServerHttp.normalize(c.baseUrl))
            .set(CONNECTION.API_KEY_ENC, secrets.encrypt(c.apiKey))
            .set(CONNECTION.WEBHOOK_TOKEN_HASH, c.webhookTokenHash)
            .set(CONNECTION.SETTINGS, json(c.settings))
            // No history flood: playback counts from the moment the connection exists.
            .set(CONNECTION.POLLED_AT, now())
            .set(CONNECTION.LAST_OK_AT, now())
            .returning(CONNECTION.ID)
            .fetchSingle()
            .id

    fun update(
        id: Long,
        name: String?,
        baseUrl: String?,
        apiKey: String?,
        autoLog: Boolean?,
        settings: ConnectionSettings?,
    ) {
        val changes =
            buildMap {
                name?.let { put(CONNECTION.NAME, it) }
                baseUrl?.let { put(CONNECTION.BASE_URL, ServerHttp.normalize(it)) }
                apiKey?.let { put(CONNECTION.API_KEY_ENC, secrets.encrypt(it)) }
                autoLog?.let { put(CONNECTION.AUTO_LOG, it) }
                settings?.let { put(CONNECTION.SETTINGS, json(it)) }
            }
        if (changes.isNotEmpty()) {
            dsl
                .update(CONNECTION)
                .set(changes)
                .where(CONNECTION.ID.eq(id))
                .execute()
        }
    }

    fun setWebhookToken(
        id: Long,
        hash: ByteArray,
    ) {
        dsl
            .update(CONNECTION)
            .set(CONNECTION.WEBHOOK_TOKEN_HASH, hash)
            .where(CONNECTION.ID.eq(id))
            .execute()
    }

    fun delete(id: Long) {
        dsl.deleteFrom(CONNECTION).where(CONNECTION.ID.eq(id)).execute()
    }

    fun access(id: Long): List<Long> =
        dsl
            .select(
                CONNECTION_ACCESS.USER_ID,
            ).from(
                CONNECTION_ACCESS,
            ).where(
                CONNECTION_ACCESS.CONNECTION_ID.eq(id),
            ).orderBy(CONNECTION_ACCESS.USER_ID)
            .fetch(CONNECTION_ACCESS.USER_ID)
            .filterNotNull()

    fun setAccess(
        id: Long,
        userIds: Set<Long>,
    ) {
        dsl.transaction { tx ->
            val db = tx.dsl()
            db.deleteFrom(CONNECTION_ACCESS).where(CONNECTION_ACCESS.CONNECTION_ID.eq(id)).execute()
            if (userIds.isNotEmpty()) {
                userIds
                    .fold(
                        db.insertInto(CONNECTION_ACCESS, CONNECTION_ACCESS.CONNECTION_ID, CONNECTION_ACCESS.USER_ID),
                    ) { q, u -> q.values(id, u) }
                    .execute()
            }
        }
    }

    fun markOk(id: Long) = stamp(id) { it.set(CONNECTION.LAST_OK_AT, now()) }

    fun markEvent(id: Long) = stamp(id) { it.set(CONNECTION.LAST_EVENT_AT, now()) }

    fun markSynced(id: Long) = stamp(id) { it.set(CONNECTION.LAST_SYNC_AT, now()) }

    fun markPolled(
        id: Long,
        at: OffsetDateTime,
    ) = stamp(id) { it.set(CONNECTION.POLLED_AT, at) }

    private fun stamp(
        id: Long,
        set: (org.jooq.UpdateSetFirstStep<ConnectionRecord>) -> org.jooq.UpdateSetMoreStep<ConnectionRecord>,
    ) {
        set(dsl.update(CONNECTION)).where(CONNECTION.ID.eq(id)).execute()
    }

    private fun ConnectionRecord.toConnection() =
        Connection(
            id = id!!,
            ownerId = ownerId!!,
            kind = ConnectionKind.of(kind!!),
            name = name!!,
            baseUrl = baseUrl!!,
            autoLog = autoLog == true,
            settings =
                settings?.let { ServerHttp.MAPPER.readValue<ConnectionSettings>(it.data()) } ?: ConnectionSettings(),
            hasWebhook = webhookTokenHash != null,
            polledAt = polledAt,
            lastSyncAt = lastSyncAt,
            lastOkAt = lastOkAt,
            lastEventAt = lastEventAt,
            createdAt = createdAt!!,
        )

    private fun json(settings: ConnectionSettings) = JSONB.valueOf(ServerHttp.MAPPER.writeValueAsString(settings))

    private fun now() = OffsetDateTime.now(ZoneOffset.UTC)
}
