package nl.lijstr.social.inbox

import nl.lijstr.platform.jooq.Tables.INBOX_ITEM
import nl.lijstr.platform.jooq.tables.records.InboxItemRecord
import nl.lijstr.social.calculation.Channels
import nl.lijstr.social.calculation.InboxActors
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.calculation.InboxSection
import nl.lijstr.social.live.Badge
import nl.lijstr.social.live.BadgeSource
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.OffsetDateTime

/** One notification to store; [bundleKey] merges it into an unread item with the same key. */
data class Notice(
    val userId: Long,
    val kind: InboxKind,
    val actor: Long?,
    val titleId: Long?,
    val ref: Map<String, Any?> = emptyMap(),
    val bundleKey: String? = null,
    /** Told at most once per [bundleKey], read or not (daily checks find the same thing again). */
    val once: Boolean = false,
)

@Repository
class InboxStore(
    private val db: DSLContext,
    private val json: JsonMapper,
    private val clock: Clock,
) : BadgeSource {
    /** Stores [notice] per [channels]; an unread bundle takes the new actor and moves to the top. */
    fun write(
        notice: Notice,
        channels: Channels,
    ): InboxItemRecord {
        val now = OffsetDateTime.now(clock)
        val open =
            notice.bundleKey?.let { key ->
                db
                    .selectFrom(INBOX_ITEM)
                    .where(
                        INBOX_ITEM.USER_ID.eq(notice.userId),
                        INBOX_ITEM.BUNDLE_KEY.eq(key),
                        INBOX_ITEM.READ_AT.isNull,
                    ).forUpdate()
                    .fetchOne()
            }
        val record = open ?: db.newRecord(INBOX_ITEM).apply { userId = notice.userId }
        return record.apply {
            kind = notice.kind.code
            actorIds = InboxActors.add(actorIds?.filterNotNull().orEmpty(), notice.actor).toTypedArray()
            titleId = notice.titleId
            ref = JSONB.valueOf(json.writeValueAsString(notice.ref))
            bundleKey = notice.bundleKey
            inInbox = (open?.inInbox ?: false) || channels.inbox
            inDigest = (open?.inDigest ?: false) || channels.digest
            createdAt = now
            doneAt = null
            store()
        }
    }

    fun told(
        userId: Long,
        bundleKey: String,
    ): Boolean = db.fetchExists(INBOX_ITEM, INBOX_ITEM.USER_ID.eq(userId), INBOX_ITEM.BUNDLE_KEY.eq(bundleKey))

    fun page(
        userId: Long,
        section: InboxSection?,
        before: Pair<OffsetDateTime, Long>?,
        limit: Int,
    ): List<InboxItemRecord> =
        db
            .selectFrom(INBOX_ITEM)
            .where(INBOX_ITEM.USER_ID.eq(userId), INBOX_ITEM.IN_INBOX.isTrue, INBOX_ITEM.DONE_AT.isNull)
            .and(section?.let { s -> INBOX_ITEM.KIND.`in`(InboxKind.of(s).map { it.code }) } ?: DSL.noCondition())
            .and(
                before?.let { DSL.row(INBOX_ITEM.CREATED_AT, INBOX_ITEM.ID).lt(it.first, it.second) }
                    ?: DSL.noCondition(),
            ).orderBy(INBOX_ITEM.CREATED_AT.desc(), INBOX_ITEM.ID.desc())
            .limit(limit)
            .fetch()

    /** Items the digest picks up: routed there, created since [since], not dealt with. */
    fun forDigest(
        userId: Long,
        since: OffsetDateTime,
    ): List<InboxItemRecord> =
        db
            .selectFrom(INBOX_ITEM)
            .where(
                INBOX_ITEM.USER_ID.eq(userId),
                INBOX_ITEM.IN_DIGEST.isTrue,
                INBOX_ITEM.DONE_AT.isNull,
                INBOX_ITEM.READ_AT.isNull,
                INBOX_ITEM.CREATED_AT.ge(since),
            ).orderBy(INBOX_ITEM.CREATED_AT.desc())
            .fetch()

    fun read(
        userId: Long,
        ids: Collection<Long>?,
    ) {
        db
            .update(INBOX_ITEM)
            .set(INBOX_ITEM.READ_AT, OffsetDateTime.now(clock))
            .where(INBOX_ITEM.USER_ID.eq(userId), INBOX_ITEM.READ_AT.isNull)
            .and(ids?.let { INBOX_ITEM.ID.`in`(it) } ?: DSL.noCondition())
            .execute()
    }

    /** False when it isn't [userId]'s. */
    fun done(
        userId: Long,
        id: Long,
    ): Boolean {
        val now = OffsetDateTime.now(clock)
        return db
            .update(INBOX_ITEM)
            .set(INBOX_ITEM.DONE_AT, now)
            .set(INBOX_ITEM.READ_AT, DSL.coalesce(INBOX_ITEM.READ_AT, now))
            .where(INBOX_ITEM.USER_ID.eq(userId), INBOX_ITEM.ID.eq(id))
            .execute() > 0
    }

    override fun badge(userId: Long): Badge {
        val unread =
            db
                .select(INBOX_ITEM.KIND, DSL.count())
                .from(INBOX_ITEM)
                .where(
                    INBOX_ITEM.USER_ID.eq(userId),
                    INBOX_ITEM.IN_INBOX.isTrue,
                    INBOX_ITEM.READ_AT.isNull,
                    INBOX_ITEM.DONE_AT.isNull,
                ).groupBy(INBOX_ITEM.KIND)
                .fetch()
        val sections =
            unread
                .groupBy({ InboxKind.of(it.value1())?.section }, { it.value2() })
                .mapNotNull { (section, counts) -> section?.let { it.code to counts.sum() } }
                .toMap()
        return Badge(sections.values.sum(), sections)
    }

    fun refOf(record: InboxItemRecord): Map<String, Any?> = json.readValue(record.ref.data(), REF_TYPE)

    private companion object {
        val REF_TYPE = object : TypeReference<Map<String, Any?>>() {}
    }
}
