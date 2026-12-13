package nl.lijstr.opinions.list

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

/** The numbers on a group's page, public ones included: what's in it without opening the lists. */
data class GroupCounts(
    /** People the viewer gets to see listed. */
    val members: Int,
    val films: Int,
    /** Films someone the viewer can see gave a score. */
    val filmsScored: Int,
    val shows: Int,
)

@RestController
@Tag(name = "groups")
class GroupCountsController(
    private val films: FilmLists,
    private val groupLists: GroupLists,
    private val visibility: VisibilityService,
    private val catalog: Catalog,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/groups/{slug}/counts")
    @Operation(operationId = "groupCounts", summary = "Members, films (and how many have scores) and shows of a group")
    fun counts(
        @PathVariable slug: String,
    ): GroupCounts {
        val viewer = currentUsers.current()?.id
        val group = visibility.visibleGroup(viewer, slug) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val rows = if (group.moviesEnabled) films.snapshot(group, Lang.EN).snapshot().rows else emptyList()
        val titleIds = groupLists.titles(group.ref.id).map { it.titleId }
        val shows =
            if (group.showsEnabled) {
                catalog
                    .listMeta(
                        titleIds,
                        Lang.EN,
                    ).titles.values
                    .count { it.kind == TitleKind.SHOW }
            } else {
                0
            }
        return GroupCounts(
            members = visibility.visibleMembers(viewer, group.ref.id).size,
            films = rows.size,
            filmsScored = rows.count { it.groupN > 0 },
            shows = shows,
        )
    }
}
