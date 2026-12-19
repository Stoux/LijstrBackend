package nl.lijstr.opinions.taste

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.TitleBasics
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Compare
import nl.lijstr.opinions.calculation.Match
import nl.lijstr.opinions.calculation.Milder
import nl.lijstr.opinions.calculation.OpenTitle
import nl.lijstr.opinions.calculation.Outstanding
import nl.lijstr.opinions.calculation.TasteMatch
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.opinions.list.Op
import nl.lijstr.opinions.profile.ProfileSupport
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CompareTitle(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
)

data class CompareDuo(
    val title: CompareTitle,
    val you: Double,
    val them: Double,
)

data class CompareTip(
    val title: CompareTitle,
    val them: Double,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CompareRow(
    val user: UserRef,
    /** Null below 20 films you both scored. */
    val match: Int?,
    val n: Int,
    /** Their share of the shared group lists they answered. */
    val filled: Int,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CompareView(
    val user: UserRef,
    val match: Match,
    /** Either of you filled in less than 80 % of the shared group lists: the numbers say less. */
    val behind: Boolean,
    val milder: Milder?,
    val fights: List<CompareDuo>,
    val bothFans: List<CompareDuo>,
    val tips: List<CompareTip>,
)

/** Vergelijk (films only in v1): you next to someone you share a group with. */
@Service
class Comparisons(
    private val taste: Taste,
    private val profiles: ProfileSupport,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
    private val catalog: Catalog,
    private val basics: TitleBasics,
) {
    fun people(viewer: Long): List<CompareRow> {
        val others =
            groups.groupsOf(viewer).flatMap { visibility.historyOwners(viewer, ContentKind.MOVIES, it.id) }.toSet() -
                viewer
        val mine = taste.filmScores(viewer)
        val refs = users.refs(others).associateBy { it.id }
        // Everyone shares the same few groups: build each group's films once, read all answers at once.
        val perGroup = mutableMapOf<Long, Set<Long>>()
        val shared =
            others
                .mapNotNull { other -> refs[other]?.let { other to sharedList(viewer, it.username, perGroup) } }
                .toMap()
        val ops = opinions.read(shared.values.flatten().toSet(), shared.keys, membersOnly = true).ops
        return shared
            .map { (other, listed) ->
                val match = TasteMatch.of(mine, taste.filmScores(other))
                CompareRow(refs.getValue(other), match.pct, match.n, filled(other, listed, ops))
            }.sortedWith(compareByDescending<CompareRow> { it.match ?: -1 }.thenByDescending { it.n })
    }

    fun with(
        viewer: Long,
        username: String,
    ): CompareView {
        val access = profiles.access(viewer, username, ContentKind.MOVIES)
        if (access.owner == viewer) throw ApiException(ErrorCode.BAD_REQUEST, "That's you", "compare_self")
        val listed = sharedList(viewer, username)
        val mine = taste.filmScores(viewer)
        val theirs = taste.filmScores(access.owner)
        val answered = answered(viewer, listed)
        val comparison = Compare.of(mine, theirs.filterKeys { it in listed }, answered)
        // Cards only for the few titles shown.
        val shown = (comparison.fights + comparison.bothFans).map { it.titleId } + comparison.tips.map { it.first }
        val meta = catalog.listMeta(shown, users.langFor(viewer)).titles
        val behind = minOf(filled(viewer, listed, true), filled(access.owner, listed, access.member)) < FILLED_ENOUGH
        return CompareView(
            user = users.refs(listOf(access.owner)).single(),
            match = TasteMatch.of(mine, theirs),
            behind = behind,
            milder = comparison.milder,
            fights =
                comparison.fights.mapNotNull { duo ->
                    meta[duo.titleId]?.let { CompareDuo(card(it), duo.you, duo.them) }
                },
            bothFans =
                comparison.bothFans.mapNotNull { duo ->
                    meta[duo.titleId]?.let { CompareDuo(card(it), duo.you, duo.them) }
                },
            tips = comparison.tips.mapNotNull { (id, them) -> meta[id]?.let { CompareTip(card(it), them) } },
        )
    }

    /** Films on the group lists [viewer] shares with [username]. */
    private fun sharedList(
        viewer: Long,
        username: String,
        perGroup: MutableMap<Long, Set<Long>> = mutableMapOf(),
    ): Set<Long> =
        profiles
            .access(viewer, username, ContentKind.MOVIES)
            .shared
            .flatMap { g ->
                perGroup.getOrPut(g.id) {
                    if (viewer in visibility.listedMembers(g.id, true)) {
                        basics.movies(groupLists.titles(g.id).map { it.titleId })
                    } else {
                        emptySet()
                    }
                }
            }.toSet()

    private fun answered(
        userId: Long,
        titles: Set<Long>,
    ): Set<Long> =
        opinions
            .read(titles, listOf(userId), membersOnly = true)
            .ops
            .filterValues { ops ->
                ops.any {
                    it.a !=
                        Answer.NONE
                }
            }.keys

    private fun filled(
        userId: Long,
        titles: Set<Long>,
        member: Boolean,
    ): Int = filled(userId, titles, opinions.read(titles, listOf(userId), membersOnly = member).ops)

    /** % of [titles] [userId] answered, from ops that may hold other people too. */
    private fun filled(
        userId: Long,
        titles: Set<Long>,
        ops: Map<Long, List<Op>>,
    ): Int {
        val open =
            titles.map { id ->
                OpenTitle(id, ops[id]?.firstOrNull { it.u == userId }?.a ?: Answer.NONE, false, false, false, 0, null)
            }
        return Outstanding.filled(open).pct
    }

    private fun card(meta: FilmMeta) = CompareTitle(meta.id, meta.title, meta.subtitle, meta.year, meta.poster)

    private companion object {
        const val FILLED_ENOUGH = 80
    }
}

@RestController
@Tag(name = "social")
class CompareController(
    private val comparisons: Comparisons,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/compare")
    @Operation(operationId = "comparePeople", summary = "Everyone you share a group with, best film match first")
    fun people(): List<CompareRow> = comparisons.people(currentUsers.require().id)

    @GetMapping("/compare/{username}")
    @Operation(operationId = "compareWith", summary = "You next to them: match, milder, fights, both fans, tips")
    fun with(
        @PathVariable username: String,
    ): CompareView = comparisons.with(currentUsers.require().id, username)
}
