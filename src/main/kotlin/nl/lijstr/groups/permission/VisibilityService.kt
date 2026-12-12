package nl.lijstr.groups.permission

import nl.lijstr.groups.group.GroupRepository
import nl.lijstr.groups.group.GroupRow
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserDirectory
import org.springframework.stereotype.Service

/**
 * The one place that answers "can viewer X see user Y's data of kind T in group G". Every module
 * that shows someone's ratings, watches or comments in a group goes through here. Anonymous
 * viewer = null. Unknown groups and owners are simply not visible.
 */
@Service
class VisibilityService(
    private val groups: GroupRepository,
    private val users: UserDirectory,
) {
    fun canSee(
        viewer: Long?,
        owner: Long,
        kind: ContentKind,
        groupId: Long,
    ): Boolean {
        val group = facts(groupId)
        val ownerFacts = users.facts(listOf(owner))[owner]
        return group != null && ownerFacts != null && VisibilityRules.canSee(viewer, ownerFacts, kind, group)
    }

    /** Everyone whose [kind] data [viewer] sees in [groupId]. */
    fun visibleOwners(
        viewer: Long?,
        kind: ContentKind,
        groupId: Long,
    ): Set<Long> {
        val group = facts(groupId)?.takeIf { VisibilityRules.canSeeGroup(viewer, it) } ?: return emptySet()
        return users
            .facts(group.memberIds)
            .values
            .filter { VisibilityRules.canSee(viewer, it, kind, group) }
            .mapTo(mutableSetOf()) { it.id }
    }

    /** Your groups when logged in; the public groups when not. */
    fun viewerGroups(viewer: Long?): List<GroupRef> =
        (viewer?.let(groups::groupsOf) ?: groups.findPublic()).map(GroupRow::ref)

    fun canSeeGroup(
        viewer: Long?,
        groupId: Long,
    ): Boolean = facts(groupId)?.let { VisibilityRules.canSeeGroup(viewer, it) } ?: false

    /** The members [viewer] gets to see listed (non-members only see public profiles). */
    fun visibleMembers(
        viewer: Long?,
        groupId: Long,
    ): Set<Long> {
        val group = facts(groupId) ?: return emptySet()
        return users
            .facts(group.memberIds)
            .values
            .filter { VisibilityRules.canSeeMember(viewer, it, group) }
            .mapTo(mutableSetOf()) { it.id }
    }

    private fun facts(groupId: Long): GroupFacts? =
        groups.findById(groupId)?.let {
            GroupFacts(it.id, it.public, it.moviesEnabled, it.showsEnabled, groups.memberIds(it.id))
        }
}
