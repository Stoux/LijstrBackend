package nl.lijstr.identity.account

import nl.lijstr.identity.Me
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.twofactor.TwoFactor
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Service

@Service
class MeService(
    private val users: UserRepository,
    private val twoFactor: TwoFactor,
    private val groups: UserGroupsLookup,
    private val directory: UserDirectory,
    private val emailChanges: EmailChanges,
) {
    fun me(userId: Long): Me {
        val user = users.findById(userId) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        val initials = directory.refs(groups.coMemberIds(userId) + userId).first { it.id == userId }.initials
        return Me(
            id = user.id,
            username = user.username,
            displayName = user.displayName,
            initials = initials,
            color = user.color,
            email = user.email,
            pendingEmail = emailChanges.pending(userId),
            uiLang = user.uiLang,
            profilePublic = user.profilePublic,
            permissions = users.permissionsOf(userId).sortedBy { it.ordinal },
            groups = groups.groupsOf(userId),
            hasPassword = user.passwordHash != null,
            passkeyCount = users.passkeyCount(userId),
            twoFactor = twoFactor.enabled(userId),
            recoveryCodesLeft = twoFactor.recoveryLeft(userId),
            onboarding = user.onboarding,
            memberSince = user.createdAt,
        )
    }
}
