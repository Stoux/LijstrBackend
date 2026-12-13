package nl.lijstr.opinions.profile

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import nl.lijstr.catalog.Catalog
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Favourites
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.RATING
import org.jooq.DSLContext
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FavouriteTitle(
    val slot: Int,
    val id: Long,
    /** movie or show. */
    val kind: String,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    /** Their score, when the viewer may see it. */
    val s: Double?,
    /** Picked by them; false = filled in from their top scores. */
    val picked: Boolean,
)

data class FavouritesRequest(
    @field:Size(max = Favourites.MAX) val titleIds: List<Long>,
)

/**
 * Profile Favorieten: up to four picked titles; empty slots fall back to their best-scored titles
 * the viewer may see (data-model.md, `favourite`).
 */
@RestController
@Tag(name = "films")
class ProfileFavourites(
    private val db: DSLContext,
    private val favourites: Favourites,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val catalog: Catalog,
) {
    @GetMapping("/users/{username}/favourites")
    @Operation(operationId = "getFavourites", summary = "Four titles: picked first (by slot), then their top scores")
    fun get(
        @PathVariable username: String,
    ): List<FavouriteTitle> {
        val viewer = currentUsers.current()?.id
        val owner = users.idOf(username) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return view(viewer, owner)
    }

    @PutMapping("/me/favourites")
    @Operation(operationId = "setFavourites", summary = "Your picks in slot order (max 4, [] = all from your scores)")
    fun put(
        @Valid @RequestBody body: FavouritesRequest,
    ): List<FavouriteTitle> {
        val me = currentUsers.require().id
        val picks = body.titleIds.distinct()
        val known = catalog.listMeta(picks, users.langFor(me)).titles.keys
        if (!known.containsAll(picks)) throw ApiException(ErrorCode.BAD_REQUEST, "Unknown titles", "unknown_title")
        favourites.replace(me, picks)
        return view(me, me)
    }

    private fun view(
        viewer: Long?,
        owner: Long,
    ): List<FavouriteTitle> {
        val shared =
            groups.groupsOf(owner).filter {
                ContentKind.entries.any { kind -> visibility.canSee(viewer, owner, kind, it.id) }
            }
        if (viewer != owner && shared.isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        val member = viewer == owner || shared.any { viewer in visibility.listedMembers(it.id, true) }
        // Scores only count where the viewer could see them on the profile anyway.
        val readable =
            if (viewer ==
                owner
            ) {
                scored(owner)
            } else {
                shared.flatMap { g -> groupLists.titles(g.id).map { it.titleId } }.toSet()
            }
        val scores =
            opinions
                .read(readable, listOf(owner), membersOnly = member)
                .ops
                .mapNotNull { (id, ops) -> ops.single().s?.let { id to it } }
                .toMap()
        val picks = favourites.of(owner)
        val fill =
            scores.entries
                .sortedByDescending { it.value }
                .map { it.key }
                .filter { it !in picks }
        val chosen = (picks.map { it to true } + fill.map { it to false }).take(Favourites.MAX)
        val meta = catalog.listMeta(chosen.map { it.first }, users.langFor(viewer)).titles
        return chosen.mapIndexedNotNull { i, (id, picked) ->
            meta[id]?.let {
                FavouriteTitle(i + 1, id, it.kind.db, it.title, it.subtitle, it.year, it.poster, scores[id], picked)
            }
        }
    }

    private fun scored(owner: Long): Set<Long> =
        db
            .select(RATING.TITLE_ID)
            .from(RATING)
            .where(RATING.USER_ID.eq(owner), RATING.SEASON_ID.isNull, RATING.LATEST.isTrue)
            .fetchSet(RATING.TITLE_ID)
}
