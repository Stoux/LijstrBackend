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
    /** Whether [viewer] sees [owner]'s history (profile) of [kind] through [groupId]. */
    fun canSee(
        viewer: Long?,
        owner: Long,
        kind: ContentKind,
        groupId: Long,
    ): Boolean {
        val group = facts(groupId)
        val ownerFacts = users.facts(listOf(owner))[owner]
        return group != null && ownerFacts != null &&
            VisibilityRules.canSee(viewer, ownerFacts, kind, group, history = true)
    }

    /** Everyone whose [kind] data [viewer] sees in [groupId]'s lists (deactivated people not). */
    fun visibleOwners(
        viewer: Long?,
        kind: ContentKind,
        groupId: Long,
    ): Set<Long> = owners(viewer, kind, groupId, history = false)

    /** Everyone whose [kind] ratings and comments [viewer] sees on a title page through [groupId]. */
    fun historyOwners(
        viewer: Long?,
        kind: ContentKind,
        groupId: Long,
    ): Set<Long> = owners(viewer, kind, groupId, history = true)

    private fun owners(
        viewer: Long?,
        kind: ContentKind,
        groupId: Long,
        history: Boolean,
    ): Set<Long> {
        val group = facts(groupId)?.takeIf { VisibilityRules.canSeeGroup(viewer, it) } ?: return emptySet()
        return users
            .facts(group.memberIds)
            .values
            .filter { VisibilityRules.canSee(viewer, it, kind, group, history) }
            .mapTo(mutableSetOf()) { it.id }
    }

    /** Your groups when logged in; the public groups when not. */
    fun viewerGroups(viewer: Long?): List<GroupRef> =
        (viewer?.let(groups::groupsOf) ?: groups.findPublic()).map(GroupRow::ref)

    fun canSeeGroup(
        viewer: Long?,
        groupId: Long,
    ): Boolean = facts(groupId)?.let { VisibilityRules.canSeeGroup(viewer, it) } ?: false

    /**
     * The owners every member, or with [member] false every outsider, sees. The same for all of
     * them, so a list can be built once and shared; the viewer's own data comes separately.
     */
    fun sharedOwners(
        kind: ContentKind,
        groupId: Long,
        member: Boolean,
    ): Set<Long> {
        val group = facts(groupId) ?: return emptySet()
        return users
            .facts(group.memberIds)
            .values
            .filter { VisibilityRules.isShared(it, kind, group) && (member || (group.public && it.profilePublic)) }
            .mapTo(mutableSetOf()) { it.id }
    }

    /** The member list as every member, or every outsider, sees it. */
    fun listedMembers(
        groupId: Long,
        member: Boolean,
    ): Set<Long> {
        val group = facts(groupId) ?: return emptySet()
        return users
            .facts(group.memberIds)
            .values
            .filter { if (member) it.active else VisibilityRules.canSeeMember(null, it, group) }
            .mapTo(mutableSetOf()) { it.id }
    }

    /** The group behind [slug] when [viewer] may see it; null for unknown and hidden alike. */
    fun visibleGroup(
        viewer: Long?,
        slug: String,
    ): ViewedGroup? {
        val group = groups.findBySlug(slug) ?: return null
        val facts =
            GroupFacts(group.id, group.public, group.moviesEnabled, group.showsEnabled, groups.memberIds(group.id))
        return ViewedGroup(
            group.ref(),
            viewer != null && viewer in facts.memberIds,
            group.moviesEnabled,
            group.showsEnabled,
        ).takeIf { VisibilityRules.canSeeGroup(viewer, facts) }
    }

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
