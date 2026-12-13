package nl.lijstr.opinions.search

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Ontdek: TMDB shelves (NL) marked with what's yours, plus `expected` ("Verwacht voor jou"): the
 * titles on your groups' lists you haven't seen, best Verwacht first.
 */
@RestController
@Tag(name = "films")
class DiscoverController(
    private val catalog: Catalog,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val marks: HitMarks,
) {
    @GetMapping("/discover/films")
    @Operation(
        operationId = "discoverFilms",
        summary = "An Ontdek shelf of films, with Verwacht where we have the title",
    )
    fun films(
        @Parameter(description = SHELVES) @RequestParam(defaultValue = "trending") shelf: String,
    ): List<TitleHit> = shelf(TitleKind.MOVIE, shelf)

    @GetMapping("/discover/shows")
    @Operation(
        operationId = "discoverShows",
        summary = "An Ontdek shelf of series, with Verwacht where we have the title",
    )
    fun shows(
        @Parameter(description = SHELVES) @RequestParam(defaultValue = "trending") shelf: String,
    ): List<TitleHit> = shelf(TitleKind.SHOW, shelf)

    private fun shelf(
        kind: TitleKind,
        shelf: String,
    ): List<TitleHit> {
        val viewer = currentUsers.require().id
        if (shelf.equals(EXPECTED, ignoreCase = true)) return expected(viewer, kind)
        val which =
            Shelf.entries.firstOrNull { it.name.equals(shelf, ignoreCase = true) }
                ?: throw ApiException(ErrorCode.BAD_REQUEST, "Unknown shelf", "bad_shelf")
        val cards = catalog.shelf(which, kind, users.langFor(viewer))
        return marks.mark(
            viewer,
            cards.map { TitleHit(it.id, it.tmdbId, it.kind.db, it.title, it.subtitle, it.year, it.poster) },
        )
    }

    private fun expected(
        viewer: Long,
        kind: TitleKind,
    ): List<TitleHit> {
        val listed = groups.groupsOf(viewer).flatMap { g -> groupLists.titles(g.id).map { it.titleId } }.toSet()
        val meta = catalog.listMeta(listed, users.langFor(viewer)).titles.filterValues { it.kind == kind }
        val seen =
            opinions
                .read(meta.keys, listOf(viewer), membersOnly = true)
                .ops
                .filterValues { ops -> ops.any { it.a == Answer.YES } }
                .keys
        val hits =
            (meta - seen).values.map {
                TitleHit(it.id, null, it.kind.db, it.title, it.subtitle, it.year, it.poster, it.imdb?.toDouble())
            }
        return marks
            .mark(viewer, hits)
            .filter { it.expected != null }
            .sortedWith(compareByDescending<TitleHit> { it.expected }.thenBy { it.title })
            .take(EXPECTED_SIZE)
    }

    private companion object {
        const val EXPECTED = "expected"
        const val EXPECTED_SIZE = 20
        const val SHELVES = "trending, popular, upcoming, top (TMDB) or expected (Verwacht voor jou)"
    }
}
