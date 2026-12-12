package nl.lijstr.platform.audit

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/** What an admin action touched: `user`, `title`, `group`, `connection`, `job`, ... plus its id. */
data class AuditTarget(
    val kind: String,
    val id: Long?,
)

/** An admin action, written to the audit log by the admin module in the same transaction. */
data class Audited(
    val actorId: Long?,
    /** Dotted and stable, the undo handlers and filters key on it: `title.merge`, `user.permissions`. */
    val action: String,
    val target: AuditTarget,
    /** Whatever the undo needs to put things back; shown as-is in the log. */
    val before: Map<String, Any?>? = null,
    val after: Map<String, Any?>? = null,
)

/**
 * The audit log for admin actions in any module (OPEN-QUESTIONS §28: perms, merges, match fixes,
 * deactivations, account links). An event, so modules don't depend on admin.
 */
@Component
class AuditLog(
    private val events: ApplicationEventPublisher,
) {
    fun record(
        actorId: Long?,
        action: String,
        target: AuditTarget,
        before: Map<String, Any?>? = null,
        after: Map<String, Any?>? = null,
    ) = events.publishEvent(Audited(actorId, action, target, before, after))
}

/**
 * "Terugdraaien" for one [action]: puts [entry]'s before back. Modules declare these as beans; the
 * admin module logs the undo itself (`<action>.undo`), so handlers don't record anything.
 */
interface AuditUndo {
    val action: String

    /** Throw an `ApiException` (`conflict`) when things moved on and it can't be undone any more. */
    fun undo(
        entry: Audited,
        actorId: Long,
    )
}
