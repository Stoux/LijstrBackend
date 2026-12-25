package nl.lijstr.groups.invite

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.groups.group.GroupRepository
import nl.lijstr.identity.AccountRequest
import nl.lijstr.identity.Accounts
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Me
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.Tokens
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

data class NewAccountForInvite(
    val username: String,
    val displayName: String,
    val email: String,
    val password: String,
    val uiLang: String,
)

/**
 * Admin invite links: 14 days, single use, revocable, re-sendable, optionally tied to a group.
 * A link makes a new account, or (any link, and the only way for `forExistingUser` ones) is
 * claimed by someone already logged in.
 */
@Service
class InviteService(
    private val invites: InviteRepository,
    private val groups: GroupRepository,
    private val accounts: Accounts,
    private val users: UserDirectory,
    private val mails: InviteMails,
    private val properties: LijstrProperties,
    private val transactions: TransactionTemplate,
    private val audit: AuditLog,
    private val clock: Clock,
) {
    fun create(
        createdBy: Long,
        groupId: Long?,
        email: String?,
        forExistingUser: Boolean,
        permissions: Set<Permission> = INVITABLE,
    ): InviteRow {
        groupId?.let { groups.findById(it) ?: throw ApiException(ErrorCode.NOT_FOUND, "Unknown group") }
        if (!INVITABLE.containsAll(permissions)) throw ApiException(ErrorCode.BAD_REQUEST, "Only movies and shows")
        val now = now()
        val id =
            invites.insert(
                Tokens.random(),
                groupId,
                email?.trim(),
                forExistingUser,
                createdBy,
                now,
                now.plus(VALIDITY),
                permissions,
            )
        val invite = invites.findById(id)!!
        invite.email?.let { send(invite) }
        // No address in the log: the invite id leads to it for whoever needs it.
        audit.record(
            createdBy,
            "invite.create",
            AuditTarget("invite", id),
            after =
                mapOf(
                    "groupId" to groupId,
                    "byMail" to (email != null),
                    "forExistingUser" to forExistingUser,
                    "permissions" to permissions.map { it.code }.sorted(),
                ),
        )
        return invite
    }

    fun revoke(
        id: Long,
        adminId: Long,
    ): InviteRow {
        val invite = invites.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (invite.usedAt != null) throw ApiException(ErrorCode.BAD_REQUEST, "Invite already used", "used")
        invites.revoke(id, now())
        audit.record(adminId, "invite.revoke", AuditTarget("invite", id))
        return invites.findById(id)!!
    }

    /** Gives a pending or expired link another 14 days and mails it again when it has an address. */
    fun resend(id: Long): InviteRow {
        val invite = invites.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val status = invite.status(now())
        if (status == InviteStatus.USED || status == InviteStatus.REVOKED) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Invite is ${status.code}", status.code)
        }
        invites.extend(id, now().plus(VALIDITY))
        val extended = invites.findById(id)!!
        extended.email?.let { send(extended) }
        return extended
    }

    fun preview(token: String): Pair<InviteRow, GroupRef?> {
        val invite = pending(token)
        return invite to invite.groupId?.let { groups.findById(it)?.ref() }
    }

    fun accept(
        token: String,
        account: NewAccountForInvite,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        val ip = request.remoteAddr
        accounts.guardInviteAccept(ip)
        val invite = pendingRecorded(token, ip, newAccount = true)
        val userId =
            transactions.execute {
                val id =
                    accounts.create(
                        AccountRequest(
                            account.username,
                            account.displayName,
                            account.email,
                            account.password,
                            account.uiLang,
                            invite.permissions,
                            invite.createdBy,
                        ),
                    )
                if (!invites.claim(invite.id, id, now())) throw invalid("used")
                invite.groupId?.let { groups.addMember(it, id) }
                id
            }
        accounts.recordInviteAccept(ip, userId, success = true)
        return accounts.logIn(userId, request, response)
    }

    fun acceptExisting(
        token: String,
        userId: Long,
    ): Me {
        val invite = pending(token)
        transactions.executeWithoutResult {
            if (!invites.claim(invite.id, userId, now())) throw invalid("used")
            invite.groupId?.let { groups.addMember(it, userId) }
        }
        return accounts.me(userId)
    }

    /**
     * Logged out: proves the account with its password, then claims the invite and logs in.
     * Deactivated accounts are refused like at the login: only an admin reactivates.
     */
    fun acceptWithPassword(
        token: String,
        login: String,
        password: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        val ip = request.remoteAddr
        accounts.guardInviteAccept(ip)
        val invite = pendingRecorded(token, ip, newAccount = false)
        val account = accounts.verifyPassword(login, password, ip)
        if (!account.active) refuseDeactivated(ip, account.id)
        // before the claim: with two-step login on this stops at the code, and the invite stays
        // open until the code is in and the page accepts again with the session
        accounts.logIn(account.id, request, response)
        transactions.executeWithoutResult {
            if (!invites.claim(invite.id, account.id, now())) throw invalid("used")
            invite.groupId?.let { groups.addMember(it, account.id) }
        }
        accounts.recordInviteAccept(ip, account.id, success = true)
        return accounts.me(account.id)
    }

    fun url(invite: InviteRow): String = properties.link("$INVITE_PATH/${invite.token}")

    /** Failures here count towards the per-IP limit: that's someone guessing tokens. */
    private fun pendingRecorded(
        token: String,
        ip: String,
        newAccount: Boolean,
    ): InviteRow =
        try {
            pending(token).also { if (newAccount && it.forExistingUser) throw invalid("existing_only") }
        } catch (e: ApiException) {
            accounts.recordInviteAccept(ip, null, success = false, reason = e.reason)
            throw e
        }

    private fun refuseDeactivated(
        ip: String,
        userId: Long,
    ): Nothing {
        accounts.recordInviteAccept(ip, userId, success = false, reason = "deactivated")
        throw ApiException(ErrorCode.ACCOUNT_DEACTIVATED)
    }

    private fun pending(token: String): InviteRow {
        val invite = invites.findByToken(token) ?: throw invalid("unknown")
        return when (val status = invite.status(now())) {
            InviteStatus.PENDING -> invite
            else -> throw invalid(status.code)
        }
    }

    private fun send(invite: InviteRow) {
        val inviter = users.refs(listOf(invite.createdBy)).firstOrNull()?.displayName ?: "Lijstr"
        val group = invite.groupId?.let { groups.findById(it)?.name }
        mails.invite(invite.email!!, inviter, group, url(invite), invite.forExistingUser)
    }

    private fun invalid(reason: String) = ApiException(ErrorCode.INVITE_INVALID, "Invite $reason", reason)

    private fun now() = OffsetDateTime.now(clock)

    companion object {
        val VALIDITY: Duration = Duration.ofDays(14)

        /** What an invite can grant; the rest stays an admin's call afterwards. */
        val INVITABLE: Set<Permission> = setOf(Permission.MOVIES, Permission.SHOWS)

        /** Frontend route the link points at. */
        const val INVITE_PATH = "/uitnodiging"
    }
}
