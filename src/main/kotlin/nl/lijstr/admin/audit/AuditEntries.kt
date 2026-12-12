package nl.lijstr.admin.audit

import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.audit.AuditUndo
import nl.lijstr.platform.audit.Audited
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jobs.Job
import nl.lijstr.platform.jooq.Tables.AUDIT_LOG
import nl.lijstr.platform.jooq.tables.records.AuditLogRecord
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.OffsetDateTime

data class AuditEntry(
    val id: Long,
    val actorId: Long?,
    val action: String,
    val target: AuditTarget,
    val before: Map<String, Any?>?,
    val after: Map<String, Any?>?,
    val at: OffsetDateTime,
    val undoable: Boolean,
    /** The entry that undid this one. */
    val undoneBy: Long?,
)

/** Writes [Audited] events from any module, lists them and runs "Terugdraaien". */
@Service
class AuditEntries(
    private val db: DSLContext,
    private val clock: Clock,
    undos: List<AuditUndo>,
) {
    private val json = jacksonObjectMapper()
    private val handlers = undos.associateBy { it.action }

    /** Same transaction as the action, so a rolled-back action leaves no entry. */
    @EventListener
    fun on(event: Audited) {
        insert(event)
    }

    /** Newest first; [area] = the action's first part (`user`, `title`, `account`, ...). */
    fun list(
        area: String?,
        beforeId: Long?,
        size: Int,
    ): List<AuditEntry> =
        db
            .selectFrom(AUDIT_LOG)
            .where(
                listOfNotNull(
                    area?.let { AUDIT_LOG.ACTION.startsWith("$it.") },
                    beforeId?.let { AUDIT_LOG.ID.lt(it) },
                ),
            ).orderBy(AUDIT_LOG.ID.desc())
            .limit(size)
            .fetch(::entry)

    @Transactional
    fun undo(
        id: Long,
        actorId: Long,
    ): AuditEntry {
        val record =
            db
                .selectFrom(AUDIT_LOG)
                .where(AUDIT_LOG.ID.eq(id))
                .forUpdate()
                .fetchOne()
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        val original = entry(record)
        val handler = handlers[original.action]?.takeIf { original.undoable } ?: throw ApiException(ErrorCode.CONFLICT)
        val event = Audited(original.actorId, original.action, original.target, original.before, original.after)
        handler.undo(event, actorId)
        val undoneBy =
            insert(Audited(actorId, "${original.action}$UNDO", original.target, original.after, original.before))
        db
            .update(AUDIT_LOG)
            .set(AUDIT_LOG.UNDONE_BY_ID, undoneBy)
            .where(AUDIT_LOG.ID.eq(id))
            .execute()
        return entry(db.selectFrom(AUDIT_LOG).where(AUDIT_LOG.ID.eq(undoneBy)).fetchSingle())
    }

    /** Admin actions are kept two years (OPEN-QUESTIONS §28). */
    fun purge(): Map<String, Any> {
        // Undo entries point at what they undid; clear those links first.
        val cutoff = OffsetDateTime.now(clock).minusYears(KEEP_YEARS)
        db
            .update(AUDIT_LOG)
            .setNull(AUDIT_LOG.UNDONE_BY_ID)
            .where(AUDIT_LOG.UNDONE_BY_ID.`in`(db.select(AUDIT_LOG.ID).from(AUDIT_LOG).where(AUDIT_LOG.AT.lt(cutoff))))
            .execute()
        return mapOf("deleted" to db.deleteFrom(AUDIT_LOG).where(AUDIT_LOG.AT.lt(cutoff)).execute())
    }

    private fun insert(event: Audited): Long =
        db
            .insertInto(AUDIT_LOG)
            .set(AUDIT_LOG.ACTOR_ID, event.actorId)
            .set(AUDIT_LOG.ACTION, event.action)
            .set(AUDIT_LOG.TARGET_KIND, event.target.kind)
            .set(AUDIT_LOG.TARGET_ID, event.target.id)
            .set(AUDIT_LOG.BEFORE, event.before?.let(::jsonb))
            .set(AUDIT_LOG.AFTER, event.after?.let(::jsonb))
            .set(AUDIT_LOG.AT, OffsetDateTime.now(clock))
            .returning(AUDIT_LOG.ID)
            .fetchSingle()
            .id!!

    private fun entry(r: AuditLogRecord): AuditEntry {
        val action = r.action!!
        return AuditEntry(
            id = r.id!!,
            actorId = r.actorId,
            action = action,
            target = AuditTarget(r.targetKind!!, r.targetId),
            before = r.before?.let { json.readValue<Map<String, Any?>>(it.data()) },
            after = r.after?.let { json.readValue<Map<String, Any?>>(it.data()) },
            at = r.at!!,
            undoable = r.undoneById == null && !action.endsWith(UNDO) && action in handlers,
            undoneBy = r.undoneById,
        )
    }

    private fun jsonb(value: Map<String, Any?>) = JSONB.valueOf(json.writeValueAsString(value))

    private companion object {
        const val UNDO = ".undo"
        const val KEEP_YEARS = 2L
    }
}

@Configuration(proxyBeanMethods = false)
class AuditJobs {
    @Bean
    fun jobAuditRetention(entries: AuditEntries) = Job("audit-retention", "audit-retention") { entries.purge() }
}
