package nl.lijstr.opinions.search

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.ProviderArrivals
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleBasics
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.opinions.taste.Taste
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Ontdek: TMDB shelves (NL) marked with what's yours, plus two of the titles on your groups' lists
 * you haven't seen: `expected` ("Verwacht voor jou", best Verwacht first) and `providers` ("Nieuw
 * op NL-diensten", newly streamable in the last 30 days).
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
    private val arrivals: ProviderArrivals,
    private val basics: TitleBasics,
    private val taste: Taste,
    private val clock: Clock,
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
        return when (shelf.lowercase()) {
            EXPECTED -> expected(viewer, kind)
            NEW_ON_PROVIDERS -> newOnProviders(viewer, kind)
            else -> tmdbShelf(viewer, kind, shelf)
        }
    }

    private fun tmdbShelf(
        viewer: Long,
        kind: TitleKind,
        shelf: String,
    ): List<TitleHit> {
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
        // Cards only for the top: every score at or above the 20th, so ties still sort by title.
        val scores = taste.expected(viewer, unseen(viewer, kind)).filterValues { it != null }
        val cutoff = scores.values.sortedByDescending { it }.getOrNull(SHELF_SIZE - 1)
        val top = if (cutoff == null) scores.keys else scores.filterValues { it!! >= cutoff }.keys
        return marks
            .mark(viewer, cards(viewer, top).values.map { it.hit() })
            .filter { it.expected != null }
            .sortedWith(compareByDescending<TitleHit> { it.expected }.thenBy { it.title })
            .take(SHELF_SIZE)
    }

    /** Nieuw op NL-diensten: of those, what showed up on an NL streaming service lately, newest first. */
    private fun newOnProviders(
        viewer: Long,
        kind: TitleKind,
    ): List<TitleHit> {
        val since = OffsetDateTime.now(clock).minus(NEW_WINDOW)
        val newest =
            arrivals
                .since(unseen(viewer, kind), since)
                .entries
                .sortedByDescending { it.value.at }
                .take(SHELF_SIZE)
        val meta = cards(viewer, newest.map { it.key })
        val hits = newest.mapNotNull { (id, arrival) -> meta[id]?.hit()?.copy(newOn = arrival.provider) }
        return marks.mark(viewer, hits)
    }

    /** The titles of [kind] on your groups' lists you haven't seen. */
    private fun unseen(
        viewer: Long,
        kind: TitleKind,
    ): Set<Long> {
        val listed = groups.groupsOf(viewer).flatMap { g -> groupLists.titles(g.id).map { it.titleId } }
        val ofKind = basics.kinds(listed).filterValues { it == kind }.keys
        val seen =
            opinions
                .read(ofKind, listOf(viewer), membersOnly = true)
                .ops
                .filterValues { ops -> ops.any { it.a == Answer.YES } }
                .keys
        return ofKind - seen
    }

    private fun cards(
        viewer: Long,
        ids: Collection<Long>,
    ): Map<Long, FilmMeta> = catalog.listMeta(ids, users.langFor(viewer)).titles

    private fun FilmMeta.hit() = TitleHit(id, null, kind.db, title, subtitle, year, poster, imdb?.toDouble())

    private companion object {
        const val EXPECTED = "expected"
        const val NEW_ON_PROVIDERS = "providers"
        const val SHELF_SIZE = 20
        val NEW_WINDOW: Duration = Duration.ofDays(30)
        const val SHELVES =
            "trending, popular, upcoming, top (TMDB), expected (Verwacht voor jou) or providers " +
                "(Nieuw op NL-diensten)"
    }
}
