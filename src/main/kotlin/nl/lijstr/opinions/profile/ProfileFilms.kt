package nl.lijstr.opinions.profile

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.TitleKind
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
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.RATING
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
    /** The review text when the viewer may read it. */
    val review: String?,
    val spoiler: Boolean?,
    /** On none of the shared groups' lists: only in the owner's own profile. */
    val ownOnly: Boolean = false,
)

data class DiaryEntry(
    val id: Long,
    val at: OffsetDateTime,
    val precision: WatchPrecision,
    val partial: Boolean,
)

data class ProfileFilmsView(
    val user: ProfileUser,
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
    private val profiles: ProfileSupport,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val catalog: Catalog,
    private val watches: Watches,
) {
    @GetMapping("/users/{username}/films")
    @Operation(operationId = "getProfileFilms")
    fun films(
        @PathVariable username: String,
    ): ProfileFilmsView {
        val viewer = currentUsers.current()?.id
        val access = profiles.access(viewer, username, ContentKind.MOVIES)
        val owner = access.owner
        val member = access.member
        val onLists = access.shared.flatMap { g -> groupLists.titles(g.id).map { it.titleId } }.toSet()
        val meta =
            catalog
                .listMeta(if (viewer == owner) ownTitles(owner) + onLists else onLists, users.langFor(viewer))
                .titles
                .filterValues { it.kind == TitleKind.MOVIE }
        val listed = onLists.filter { it in meta }
        val ops = opinions.read(meta.keys, listOf(owner), membersOnly = member).ops.mapValues { it.value.single() }
        val reviews = profiles.reviews(access, ops.keys)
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
                            it.imdb?.toDouble(),
                            op.a,
                            op.s,
                            op.r,
                            op.d,
                            reviews[titleId]?.text,
                            reviews[titleId]?.spoiler,
                            titleId !in onLists,
                        )
                    }
                }.sortedWith(compareByDescending<ProfileTitle> { it.d }.thenBy { it.title })
        val diary =
            watches
                .diary(owner, titles.map { it.id })
                .map { (id, w) -> DiaryEntry(id, requireNotNull(w.at), w.precision, w.partial) }
        val open = listed.map { id -> OpenTitle(id, ops[id]?.a ?: Answer.NONE, false, false, false, 0, null) }
        return ProfileFilmsView(
            profiles.header(access, Outstanding.filled(open).pct),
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

    /** Every title the owner answered or scored, on a list or not; shows drop out on the catalog kind. */
    private fun ownTitles(owner: Long): Set<Long> =
        db
            .select(TITLE_STATE.TITLE_ID)
            .from(TITLE_STATE)
            .where(TITLE_STATE.USER_ID.eq(owner))
            .union(db.select(RATING.TITLE_ID).from(RATING).where(RATING.USER_ID.eq(owner), RATING.SEASON_ID.isNull))
            .fetchSet(TITLE_STATE.TITLE_ID)
}
