package nl.lijstr.groups.permission

import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserFacts

/** The two halves of the catalog a group can share; each needs its own user permission. */
enum class ContentKind(
    val permission: Permission,
) {
    MOVIES(Permission.MOVIES),
    SHOWS(Permission.SHOWS),
}

/** A group as a viewer may open it. */
data class ViewedGroup(
    val ref: GroupRef,
    val member: Boolean,
    val moviesEnabled: Boolean,
    val showsEnabled: Boolean,
)

/** What the rules need to know about a group. */
data class GroupFacts(
    val id: Long,
    val public: Boolean,
    val moviesEnabled: Boolean,
    val showsEnabled: Boolean,
    val memberIds: Set<Long>,
) {
    fun enabled(kind: ContentKind): Boolean =
        when (kind) {
            ContentKind.MOVIES -> moviesEnabled
            ContentKind.SHOWS -> showsEnabled
        }
}

/**
 * Who sees what (lijstr-rework.md §5, §5c, §5d). Pure, so the whole matrix is unit tested.
 *
 * - A group is visible to its members, and to everyone when it's public.
 * - Owner Y's data of kind T shows in group G only when Y is a member of G, Y has the T
 *   permission and G has T enabled. Nothing is stored per group: losing membership or the
 *   permission hides it, getting it back shows all history again.
 * - Members see every shared owner. Anyone else (logged-out, or logged in but not a member) only
 *   sees it in a public group, and only for owners with a public profile.
 * - Your own data is always visible to you wherever you can see the group.
 * - The viewer's own permission doesn't matter for seeing: without it you see the group at the
 *   member level, your data just isn't shared.
 * - Deactivated people drop out of lists, member lists and pickers. What they already wrote
 *   stays on title pages and their profile while [KEEP_DEACTIVATED_HISTORY] holds.
 */
object VisibilityRules {
    /** Pending Leon's call (QA M1 #3): false hides deactivated people everywhere. */
    const val KEEP_DEACTIVATED_HISTORY = true

    fun canSeeGroup(
        viewer: Long?,
        group: GroupFacts,
    ): Boolean = group.public || isMember(viewer, group)

    /** Whether [owner]'s [kind] data is shared in [group]; [history] = on title pages, not in lists. */
    fun isShared(
        owner: UserFacts,
        kind: ContentKind,
        group: GroupFacts,
        history: Boolean = false,
    ): Boolean =
        owner.id in group.memberIds &&
            kind.permission in owner.permissions &&
            group.enabled(kind) &&
            (owner.active || (history && KEEP_DEACTIVATED_HISTORY))

    fun canSee(
        viewer: Long?,
        owner: UserFacts,
        kind: ContentKind,
        group: GroupFacts,
        history: Boolean = false,
    ): Boolean =
        when {
            !canSeeGroup(viewer, group) -> false
            viewer == owner.id -> true
            !isShared(owner, kind, group, history) -> false
            else -> isMember(viewer, group) || owner.profilePublic
        }

    /** Whether [member] appears in [group]'s member list for [viewer]. */
    fun canSeeMember(
        viewer: Long?,
        member: UserFacts,
        group: GroupFacts,
    ): Boolean =
        canSeeGroup(viewer, group) &&
            member.id in group.memberIds &&
            member.active &&
            (isMember(viewer, group) || member.profilePublic)

    private fun isMember(
        viewer: Long?,
        group: GroupFacts,
    ): Boolean = viewer != null && viewer in group.memberIds
}
