package nl.lijstr.identity.admin

import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.platform.audit.AuditUndo
import nl.lijstr.platform.audit.Audited
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Component

/** Audit actions on people (admin users screen). */
object UserAudit {
    const val PERMISSIONS = "user.permissions"
    const val DEACTIVATE = "user.deactivate"
    const val REACTIVATE = "user.reactivate"

    /** Two-step login turned off for someone; no undo (they turn it on again themselves). */
    const val TOTP_RESET = "user.totp_reset"

    fun perms(permissions: Set<Permission>): Map<String, Any?> =
        mapOf("permissions" to permissions.map { it.code }.sorted())

    fun permsOf(state: Map<String, Any?>?): Set<Permission> =
        (state?.get("permissions") as? List<*>).orEmpty().map { Permission.fromCode(it.toString()) }.toSet()

    fun moved(): Nothing = throw ApiException(ErrorCode.CONFLICT, "Changed again since", "conflict")
}

/** Puts the permissions back, unless someone changed them again since. */
@Component
class PermissionsUndo(
    private val users: UserRepository,
    private val currentUsers: CurrentUsers,
) : AuditUndo {
    override val action = UserAudit.PERMISSIONS

    override fun undo(
        entry: Audited,
        actorId: Long,
    ) {
        val id = entry.target.id ?: UserAudit.moved()
        if (users.permissionsOf(id) != UserAudit.permsOf(entry.after)) UserAudit.moved()
        users.replacePermissions(id, UserAudit.permsOf(entry.before), actorId)
        currentUsers.forget()
    }
}

/** Reactivates, unless they're active again already. */
@Component
class DeactivateUndo(
    private val users: UserRepository,
) : AuditUndo {
    override val action = UserAudit.DEACTIVATE

    override fun undo(
        entry: Audited,
        actorId: Long,
    ) {
        val user = entry.target.id?.let(users::findById) ?: UserAudit.moved()
        if (user.active) UserAudit.moved()
        users.setDeactivated(user.id, null)
    }
}
