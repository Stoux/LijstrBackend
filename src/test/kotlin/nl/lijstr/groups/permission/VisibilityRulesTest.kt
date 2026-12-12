package nl.lijstr.groups.permission

import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserFacts
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VisibilityRulesTest {
    enum class Viewer { ANONYMOUS, OUTSIDER, MEMBER, OWNER }

    private val owner = 1L
    private val member = 2L
    private val outsider = 3L

    private fun viewerId(viewer: Viewer): Long? =
        when (viewer) {
            Viewer.ANONYMOUS -> null
            Viewer.OUTSIDER -> outsider
            Viewer.MEMBER -> member
            Viewer.OWNER -> owner
        }

    /** One combination; [expected] restates the rules from the docs independently of the code. */
    data class Case(
        val kind: ContentKind,
        val viewer: Viewer,
        val ownerIsMember: Boolean,
        val ownerHasPermission: Boolean,
        val kindEnabled: Boolean,
        val groupPublic: Boolean,
        val profilePublic: Boolean,
    ) {
        val expected: Boolean
            get() {
                val viewerSeesGroup =
                    groupPublic || viewer == Viewer.MEMBER || (viewer == Viewer.OWNER && ownerIsMember)
                val shared = ownerIsMember && ownerHasPermission && kindEnabled
                return when {
                    !viewerSeesGroup -> false
                    viewer == Viewer.OWNER -> true
                    !shared -> false
                    else -> viewer == Viewer.MEMBER || profilePublic
                }
            }
    }

    /**
     * Every combination of kind × viewer × owner membership × owner permission × group flag ×
     * group public × owner profile public (256 cases).
     */
    @ParameterizedTest
    @MethodSource("matrix")
    fun `full matrix`(case: Case) {
        val group =
            GroupFacts(
                id = 10,
                public = case.groupPublic,
                // The other kind's flag is always the opposite, so it can't leak into the answer.
                moviesEnabled = (case.kind == ContentKind.MOVIES) == case.kindEnabled,
                showsEnabled = (case.kind == ContentKind.SHOWS) == case.kindEnabled,
                memberIds = setOfNotNull(member, owner.takeIf { case.ownerIsMember }),
            )
        // The other kind's permission is always there and never helps.
        val permissions =
            setOfNotNull(case.kind.permission.takeIf { case.ownerHasPermission }, otherPermission(case.kind))
        val ownerFacts = UserFacts(owner, permissions, case.profilePublic, active = true)

        assertEquals(
            case.expected,
            VisibilityRules.canSee(viewerId(case.viewer), ownerFacts, case.kind, group),
            "$case",
        )
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "member sees a fellow member's movies in a private group,       MEMBER,    true,  false, false, true",
        "anonymous sees nothing in a private group,                     ANONYMOUS, true,  false, true,  false",
        "anonymous sees a public profile in a public group,             ANONYMOUS, true,  true,  true,  true",
        "anonymous doesn't see a private profile in a public group,     ANONYMOUS, true,  true,  false, false",
        "a logged-in outsider counts as anonymous,                      OUTSIDER,  true,  true,  false, false",
        "without the permission nothing is shared,                      MEMBER,    false, false, false, false",
    )
    fun `the cases from the docs`(
        description: String,
        viewer: Viewer,
        ownerHasMovies: Boolean,
        groupPublic: Boolean,
        profilePublic: Boolean,
        expected: Boolean,
    ) {
        val group =
            GroupFacts(10, groupPublic, moviesEnabled = true, showsEnabled = true, memberIds = setOf(owner, member))
        val ownerFacts =
            UserFacts(owner, if (ownerHasMovies) setOf(Permission.MOVIES) else emptySet(), profilePublic, active = true)

        assertEquals(
            expected,
            VisibilityRules.canSee(viewerId(viewer), ownerFacts, ContentKind.MOVIES, group),
            description,
        )
    }

    @Test
    fun `a shows-only user shares shows but not movies`() {
        val group =
            GroupFacts(10, public = false, moviesEnabled = true, showsEnabled = true, memberIds = setOf(owner, member))
        val showsOnly = UserFacts(owner, setOf(Permission.SHOWS), profilePublic = false, active = true)

        assertTrue(VisibilityRules.canSee(member, showsOnly, ContentKind.SHOWS, group))
        assertFalse(VisibilityRules.canSee(member, showsOnly, ContentKind.MOVIES, group))
    }

    @Test
    fun `member lists follow the same public-profile rule`() {
        val group =
            GroupFacts(10, public = true, moviesEnabled = true, showsEnabled = true, memberIds = setOf(owner, member))
        val privateProfile = UserFacts(owner, emptySet(), profilePublic = false, active = true)
        val publicProfile = UserFacts(member, emptySet(), profilePublic = true, active = true)

        assertTrue(VisibilityRules.canSeeMember(member, privateProfile, group))
        assertFalse(VisibilityRules.canSeeMember(null, privateProfile, group))
        assertTrue(VisibilityRules.canSeeMember(null, publicProfile, group))
        assertFalse(VisibilityRules.canSeeMember(null, UserFacts(outsider, emptySet(), true, active = true), group))
        assertFalse(VisibilityRules.canSeeMember(null, publicProfile, group.copy(public = false)))
    }

    @Test
    fun `deactivated people leave lists and member lists, their history stays`() {
        val group =
            GroupFacts(10, public = true, moviesEnabled = true, showsEnabled = true, memberIds = setOf(owner, member))
        val gone = UserFacts(owner, setOf(Permission.MOVIES), profilePublic = true, active = false)

        assertFalse(VisibilityRules.canSeeMember(member, gone, group))
        assertFalse(VisibilityRules.isShared(gone, ContentKind.MOVIES, group))
        assertFalse(VisibilityRules.canSee(member, gone, ContentKind.MOVIES, group))
        assertEquals(
            VisibilityRules.KEEP_DEACTIVATED_HISTORY,
            VisibilityRules.canSee(member, gone, ContentKind.MOVIES, group, history = true),
        )
    }

    private fun otherPermission(kind: ContentKind) =
        when (kind) {
            ContentKind.MOVIES -> Permission.SHOWS
            ContentKind.SHOWS -> Permission.MOVIES
        }

    companion object {
        private const val FLAGS = 5

        @JvmStatic
        fun matrix(): List<Case> =
            ContentKind.entries.flatMap { kind ->
                Viewer.entries.flatMap { viewer ->
                    (0 until (1 shl FLAGS)).map { bits ->
                        fun flag(i: Int) = bits and (1 shl i) != 0
                        Case(kind, viewer, flag(0), flag(1), flag(2), flag(3), flag(4))
                    }
                }
            }
    }
}
