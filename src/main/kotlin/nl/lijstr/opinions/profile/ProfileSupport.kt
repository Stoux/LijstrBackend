package nl.lijstr.opinions.profile

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.calculation.Match
import nl.lijstr.opinions.calculation.TasteMatch
import nl.lijstr.opinions.taste.Taste
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.RATING
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component

/** Whose profile this is, for the header. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProfileUser(
    val user: UserRef,
    val profilePublic: Boolean,
    /** Share of the group-listed films they answered; own profile and members only, films view only. */
    val filled: Int?,
    /** "% eens met jou" on films; logged in and someone else only. */
    val match: Match? = null,
)

data class ProfileReview(
    val text: String,
    val spoiler: Boolean,
)

data class ProfileAccess(
    val viewer: Long?,
    val owner: Long,
    /** Groups through which the viewer may see the owner's data. */
    val shared: List<GroupRef>,
    /** Own profile, or a fellow member: members-only reviews show. */
    val member: Boolean,
)

/** Who may open whose profile, the header and the readable reviews; shared by films and series. */
@Component
class ProfileSupport(
    private val db: DSLContext,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val taste: Taste,
) {
    /** 404 for unknown people and for people the viewer can't see anywhere. */
    fun access(
        viewer: Long?,
        username: String,
        kind: ContentKind,
    ): ProfileAccess {
        val owner = users.idOf(username) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val shared = groups.groupsOf(owner).filter { visibility.canSee(viewer, owner, kind, it.id) }
        if (viewer != owner && shared.isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        val member = viewer == owner || shared.any { viewer in visibility.listedMembers(it.id, true) }
        return ProfileAccess(viewer, owner, shared, member)
    }

    fun header(
        access: ProfileAccess,
        filled: Int?,
    ): ProfileUser {
        val facts = users.facts(listOf(access.owner)).getValue(access.owner)
        val match =
            access.viewer
                ?.takeIf {
                    it != access.owner
                }?.let { TasteMatch.of(taste.filmScores(it), taste.filmScores(access.owner)) }
        return ProfileUser(
            users.refs(listOf(access.owner)).single(),
            facts.profilePublic,
            filled?.takeIf { access.member },
            match,
        )
    }

    /** The owner's title-level reviews on [titleIds] the viewer may read. */
    fun reviews(
        access: ProfileAccess,
        titleIds: Collection<Long>,
    ): Map<Long, ProfileReview> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(RATING.TITLE_ID, RATING.REVIEW, RATING.REVIEW_SPOILER)
                .from(RATING)
                .where(
                    RATING.USER_ID.eq(access.owner),
                    RATING.TITLE_ID.`in`(titleIds),
                    RATING.SEASON_ID.isNull,
                    RATING.LATEST.isTrue,
                    RATING.REVIEW.isNotNull,
                ).and(if (access.member) DSL.noCondition() else RATING.VISIBILITY.eq("public"))
                .fetch()
                .associate { it.value1() to ProfileReview(it.value2(), it.value3()) }
        }
}
