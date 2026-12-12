package nl.lijstr.opinions.search

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.opinions.list.Op
import nl.lijstr.opinions.taste.Taste
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** A title as search, discover and person pages show it, with what's yours about it. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleHit(
    /** Our id; absent for a TMDB title we don't have yet (`POST /titles/ensure` first). */
    val id: Long?,
    val tmdbId: Long?,
    val kind: String,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val imdb: Double? = null,
    /** Ids of your groups that have it on their list. */
    val onGroupLists: List<Long> = emptyList(),
    val mine: Op? = null,
    val expected: Double? = null,
)

data class SearchResult(
    val local: List<TitleHit>,
    /** TMDB hits we don't have yet. */
    val tmdb: List<TitleHit>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PersonCreditHit(
    val title: TitleHit,
    /** cast or crew. */
    val role: String,
    val character: String?,
    val job: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PersonPage(
    val tmdbId: Long,
    val name: String,
    val profile: String?,
    val bio: String?,
    val credits: List<PersonCreditHit>,
)

data class EnsureRequest(
    @field:Schema(allowableValues = ["movie", "show"]) @field:Pattern(regexp = "movie|show") val kind: String,
    @field:Positive val tmdbId: Long,
)

data class Ensured(
    val id: Long,
)

/** Search (ours first, TMDB for the rest), Ontdek shelves and person pages, all marked with your bits. */
@RestController
@Tag(name = "films")
class SearchController(
    private val catalog: Catalog,
    private val sync: CatalogSync,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val taste: Taste,
) {
    @GetMapping("/search")
    @Operation(operationId = "search", summary = "Our catalog first (typo tolerant), then TMDB for what we don't have")
    fun search(
        @RequestParam q: String,
        @RequestParam(required = false, defaultValue = "movie") kind: String,
    ): SearchResult {
        val viewer = currentUsers.require().id
        val query = q.trim()
        if (query.length !in
            MIN_QUERY..MAX_QUERY
        ) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Query 2-100 characters", "bad_query")
        }
        val lang = users.langFor(viewer)
        val titleKind = kindOf(kind)
        val local =
            catalog.search(query, lang, titleKind).map {
                TitleHit(it.id, null, it.kind.db, it.title, it.subtitle, it.year, it.poster, it.imdb?.toDouble())
            }
        val known = local.mapNotNull { it.id }.toSet()
        // Without a TMDB key search still works, on our own catalog only.
        val hits = if (sync.enabled) catalog.searchTmdb(query, lang, titleKind) else emptyList()
        val tmdb =
            hits
                .filter { it.id == null || it.id !in known }
                .map { TitleHit(it.id, it.tmdbId, it.kind.db, it.title, it.subtitle, it.year, it.poster) }
        return SearchResult(mark(viewer, local), mark(viewer, tmdb))
    }

    @PostMapping("/titles/ensure")
    @Operation(operationId = "ensureTitle", summary = "Our id for a TMDB title, pulling it in when new")
    fun ensure(
        @Valid @RequestBody body: EnsureRequest,
    ): Ensured {
        currentUsers.require()
        requireTmdb()
        return Ensured(catalog.ensureTitle(kindOf(body.kind), body.tmdbId))
    }

    @GetMapping("/discover/films")
    @Operation(
        operationId = "discoverFilms",
        summary = "An Ontdek shelf (TMDB, NL), with Verwacht where we have the title",
    )
    fun discover(
        @RequestParam(defaultValue = "trending") shelf: String,
    ): List<TitleHit> {
        val viewer = currentUsers.require().id
        val which =
            Shelf.entries.firstOrNull { it.name.equals(shelf, ignoreCase = true) }
                ?: throw ApiException(ErrorCode.BAD_REQUEST, "Unknown shelf", "bad_shelf")
        requireTmdb()
        val cards = catalog.shelf(which, TitleKind.MOVIE, users.langFor(viewer))
        return mark(
            viewer,
            cards.map { TitleHit(it.id, it.tmdbId, it.kind.db, it.title, it.subtitle, it.year, it.poster) },
        )
    }

    @GetMapping("/people/{tmdbId}")
    @Operation(
        operationId = "getPerson",
        summary = "Full filmography, live from TMDB, marked with lists and your answers",
    )
    fun person(
        @PathVariable tmdbId: Long,
    ): PersonPage {
        val viewer = currentUsers.require().id
        requireTmdb()
        val person = catalog.person(tmdbId, users.langFor(viewer)) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val hits =
            mark(
                viewer,
                person.credits.map {
                    TitleHit(it.id, it.tmdbId, it.kind.db, it.title, it.subtitle, it.year, it.poster)
                },
                withExpected = false,
            )
        val credits =
            person.credits.zip(
                hits,
            ) { credit, hit -> PersonCreditHit(hit, credit.role, credit.character, credit.job) }
        return PersonPage(person.tmdbId, person.name, person.profile, person.bio, credits)
    }

    /** Adds your groups' lists, your answer and (when asked) Verwacht to hits we have in the catalog. */
    private fun mark(
        viewer: Long,
        hits: List<TitleHit>,
        withExpected: Boolean = true,
    ): List<TitleHit> {
        val ids = hits.mapNotNull { it.id }
        if (ids.isEmpty()) return hits
        val listed = groupLists.listing(ids, groups.groupsOf(viewer).map { it.id })
        val mine = opinions.read(ids, listOf(viewer), membersOnly = true).ops
        val expected = if (withExpected) taste.expected(viewer, ids) else emptyMap()
        return hits.map { hit ->
            val id = hit.id ?: return@map hit
            hit.copy(onGroupLists = listed[id].orEmpty(), mine = mine[id]?.firstOrNull(), expected = expected[id])
        }
    }

    private fun requireTmdb() {
        if (!sync.enabled) throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "TMDB is not configured", "tmdb_off")
    }

    private fun kindOf(kind: String): TitleKind =
        TitleKind.entries.firstOrNull { it.db == kind }
            ?: throw ApiException(ErrorCode.BAD_REQUEST, "movie or show", "bad_kind")

    private companion object {
        const val MIN_QUERY = 2
        const val MAX_QUERY = 100
    }
}
