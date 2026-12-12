package nl.lijstr.groups.group

import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserGroupsLookup
import org.springframework.stereotype.Component

@Component
class GroupMembershipLookup(
    private val groups: GroupRepository,
) : UserGroupsLookup {
    override fun groupsOf(userId: Long): List<GroupRef> = groups.groupsOf(userId).map { it.ref() }

    override fun coMemberIds(userId: Long): Set<Long> = groups.coMemberIds(userId)
}
