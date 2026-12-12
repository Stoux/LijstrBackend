package nl.lijstr.opinions.profile

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Filled
import nl.lijstr.opinions.calculation.OpenTitle
import nl.lijstr.opinions.calculation.Outstanding
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.catalog.CatalogReads
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.watching.WatchPrecision
import nl.lijstr.watching.Watches
import org.jooq.DSLContext
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProfileStats(
    val seen: Int,
    val scored: Int,
    val reviews: Int,
    val avg: Double?,
    /** Own profile and members only; hidden on the public profile. */
    val filled: Filled?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProfileTitle(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val imdb: Double?,
    val a: Answer,
    val s: Double?,
    val r: Boolean?,
    val d: LocalDate?,
)

data class DiaryEntry(
    val id: Long,
    val at: OffsetDateTime,
    val precision: WatchPrecision,
    val partial: Boolean,
)

data class ProfileFilmsView(
    val stats: ProfileStats,
    val titles: List<ProfileTitle>,
    val diary: List<DiaryEntry>,
)

/**
 * Someone's films as the viewer may see them: you see all of yours (also scores on titles that
 * aren't on any group list); others only on the lists of groups where you may see them.
 */
@RestController
@Tag(name = "films")
class ProfileFilms(
    private val db: DSLContext,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val catalog: CatalogReads,
    private val watches: Watches,
) {
    @GetMapping("/users/{username}/films")
    @Operation(operationId = "getProfileFilms")
    fun films(
        @PathVariable username: String,
    ): ProfileFilmsView {
        val viewer = currentUsers.current()?.id
        val owner = users.idOf(username) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val shared = groups.groupsOf(owner).filter { visibility.canSee(viewer, owner, ContentKind.MOVIES, it.id) }
        if (viewer != owner && shared.isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        val member = viewer == owner || shared.any { viewer in visibility.listedMembers(it.id, true) }
        val listed = shared.flatMap { g -> groupLists.titles(g.id, KIND).map { it.titleId } }.toSet()
        val ids = if (viewer == owner) ownTitles(owner) + listed else listed
        val ops = opinions.read(ids, listOf(owner), membersOnly = member).ops.mapValues { it.value.single() }
        val meta = catalog.films(ops.keys, viewer?.let(users::uiLang) ?: "nl").associateBy { it.id }
        val titles =
            ops
                .mapNotNull { (titleId, op) ->
                    meta[titleId]?.let {
                        ProfileTitle(
                            it.id,
                            it.title,
                            it.subtitle,
                            it.year,
                            it.poster,
                            it.imdb,
                            op.a,
                            op.s,
                            op.r,
                            op.d,
                        )
                    }
                }.sortedWith(compareByDescending<ProfileTitle> { it.d }.thenBy { it.title })
        val diary =
            watches
                .diary(
                    owner,
                    if (viewer ==
                        owner
                    ) {
                        null
                    } else {
                        ids
                    },
                ).map { (id, w) -> DiaryEntry(id, requireNotNull(w.at), w.precision, w.partial) }
        val open = listed.map { id -> OpenTitle(id, ops[id]?.a ?: Answer.NONE, false, false, false, 0, null) }
        return ProfileFilmsView(
            ProfileStats(
                seen = titles.count { it.a == Answer.YES },
                scored = titles.count { it.s != null },
                reviews = titles.count { it.r == true },
                avg = Scores.average(titles.mapNotNull { it.s })?.value,
                filled = Outstanding.filled(open).takeIf { member },
            ),
            titles,
            diary,
        )
    }

    /** Every movie the owner answered or scored, on a list or not. */
    private fun ownTitles(owner: Long): Set<Long> =
        db
            .select(TITLE_STATE.TITLE_ID)
            .from(TITLE_STATE)
            .join(TITLE)
            .on(TITLE.ID.eq(TITLE_STATE.TITLE_ID))
            .where(TITLE_STATE.USER_ID.eq(owner), TITLE.KIND.eq(KIND))
            .union(
                db
                    .select(RATING.TITLE_ID)
                    .from(RATING)
                    .join(TITLE)
                    .on(TITLE.ID.eq(RATING.TITLE_ID))
                    .where(RATING.USER_ID.eq(owner), RATING.SEASON_ID.isNull, TITLE.KIND.eq(KIND)),
            ).fetchSet(TITLE_STATE.TITLE_ID)

    private companion object {
        const val KIND = "movie"
    }
}
