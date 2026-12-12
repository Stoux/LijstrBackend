package nl.lijstr.groups.permission

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The service on real data: membership, permissions and flags read from the database. */
class VisibilityServiceTest : IntegrationTest() {
    @Autowired
    private lateinit var visibility: VisibilityService

    @Test
    fun `members see shared owners, outsiders only public profiles in public groups`() {
        val movies = fixtures.user(permissions = setOf(Permission.MOVIES), profilePublic = true)
        val showsOnly = fixtures.user(permissions = setOf(Permission.SHOWS))
        val viewer = fixtures.user(permissions = emptySet())
        val (groupId, _) = fixtures.group(public = true, members = arrayOf(movies, showsOnly, viewer))

        // The viewer always sees their own data, even without the permission to share it.
        assertEquals(setOf(movies.id, viewer.id), visibility.visibleOwners(viewer.id, ContentKind.MOVIES, groupId))
        assertEquals(setOf(showsOnly.id, viewer.id), visibility.visibleOwners(viewer.id, ContentKind.SHOWS, groupId))
        assertEquals(setOf(movies.id), visibility.visibleOwners(null, ContentKind.MOVIES, groupId))
        assertEquals(emptySet(), visibility.visibleOwners(null, ContentKind.SHOWS, groupId))
        assertTrue(visibility.canSee(viewer.id, movies.id, ContentKind.MOVIES, groupId))
        assertFalse(visibility.canSee(viewer.id, movies.id, ContentKind.SHOWS, groupId))
        assertEquals(setOf(movies.id), visibility.visibleMembers(null, groupId))
        assertEquals(setOf(movies.id, showsOnly.id, viewer.id), visibility.visibleMembers(viewer.id, groupId))
    }

    @Test
    fun `leaving the group or a disabled flag hides everything, without touching data`() {
        val owner = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val viewer = fixtures.user()
        val (groupId, _) = fixtures.group(showsEnabled = false, members = arrayOf(owner, viewer))

        assertTrue(visibility.canSee(viewer.id, owner.id, ContentKind.MOVIES, groupId))
        assertFalse(visibility.canSee(viewer.id, owner.id, ContentKind.SHOWS, groupId))

        db.execute("delete from group_member where group_id = $groupId and user_id = ${owner.id}")

        assertFalse(visibility.canSee(viewer.id, owner.id, ContentKind.MOVIES, groupId))
    }

    @Test
    fun `private groups are invisible from outside, unknown ones to everyone`() {
        val member = fixtures.user()
        val outsider = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(member))

        assertTrue(visibility.canSeeGroup(member.id, groupId))
        assertFalse(visibility.canSeeGroup(outsider.id, groupId))
        assertFalse(visibility.canSeeGroup(null, groupId))
        assertFalse(visibility.canSeeGroup(member.id, -1))
        assertFalse(visibility.canSee(member.id, member.id, ContentKind.MOVIES, -1))
        assertFalse(visibility.canSee(member.id, -1, ContentKind.MOVIES, groupId))
        assertEquals(emptySet(), visibility.visibleOwners(outsider.id, ContentKind.MOVIES, groupId))
        assertEquals(emptySet(), visibility.visibleOwners(member.id, ContentKind.MOVIES, -1))
        assertEquals(emptySet(), visibility.visibleMembers(member.id, -1))
    }

    @Test
    fun `viewer groups are your own groups, or the public ones when logged out`() {
        val member = fixtures.user()
        val (privateId, _) = fixtures.group(members = arrayOf(member))
        val (publicId, _) = fixtures.group(public = true)

        assertEquals(listOf(privateId), visibility.viewerGroups(member.id).map { it.id })
        val anonymous = visibility.viewerGroups(null).map { it.id }
        assertTrue(publicId in anonymous)
        assertFalse(privateId in anonymous)
    }
}
