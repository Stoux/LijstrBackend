package nl.lijstr.identity

import com.fasterxml.jackson.annotation.JsonInclude

/** A person as other screens show them. */
data class UserRef(
    val id: Long,
    val username: String,
    val displayName: String,
    val initials: String,
    val avatarUrl: String? = null,
    /** Their own avatar colour (`#rrggbb`); absent = the default for their id. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val color: String? = null,
)

/** A group as menus and links show it. */
data class GroupRef(
    val id: Long,
    val slug: String,
    val name: String,
)

/** Implemented by the groups module, so identity can list a user's groups without depending on it. */
interface UserGroupsLookup {
    fun groupsOf(userId: Long): List<GroupRef>

    /** Everyone sharing a group with [userId], including themselves (initials are unique among them). */
    fun coMemberIds(userId: Long): Set<Long>
}

/** What visibility rules need to know about a person. */
data class UserFacts(
    val id: Long,
    val permissions: Set<Permission>,
    val profilePublic: Boolean,
    /** False once deactivated. */
    val active: Boolean,
)
