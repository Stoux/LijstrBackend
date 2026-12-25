package nl.lijstr.opinions.search

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.ProviderRef
import nl.lijstr.catalog.TitleKind
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.list.Op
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
    /** Nieuw op NL-diensten: the service it just showed up on. */
    val newOn: ProviderRef? = null,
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
    /** Our person id (cast links on title pages use it); absent for someone only TMDB knows. */
    val personId: Long? = null,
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
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val marks: HitMarks,
) {
    @GetMapping("/search")
    @Operation(operationId = "search", summary = "Our catalog first (typo tolerant), then TMDB for what we don't have")
    fun search(
        @RequestParam q: String,
        @Parameter(
            description = "movie, show, or all: films and series together, best match first",
            schema = Schema(allowableValues = ["movie", "show", "all"]),
        )
        @RequestParam(required = false, defaultValue = "movie")
        kind: String,
    ): SearchResult {
        val viewer = currentUsers.require().id
        val query = searchQuery(q)
        val lang = users.langFor(viewer)
        val titleKind = if (kind == ALL_KINDS) null else kindOf(kind)
        val local =
            catalog.search(query, lang, titleKind).map {
                TitleHit(it.id, null, it.kind.db, it.title, it.subtitle, it.year, it.poster, it.imdb?.toDouble())
            }
        val known = local.mapNotNull { it.id }.toSet()
        val tmdb =
            catalog
                .searchTmdb(query, lang, titleKind)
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
        return Ensured(catalog.ensureTitle(kindOf(body.kind), body.tmdbId))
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
        return PersonPage(person.tmdbId, person.name, person.profile, person.bio, credits, person.personId)
    }

    private fun mark(
        viewer: Long,
        hits: List<TitleHit>,
        withExpected: Boolean = true,
    ) = marks.mark(viewer, hits, withExpected)

    private fun kindOf(kind: String): TitleKind =
        TitleKind.entries.firstOrNull { it.db == kind }
            ?: throw ApiException(ErrorCode.BAD_REQUEST, "movie or show", "bad_kind")
}

private const val ALL_KINDS = "all"
private const val MIN_QUERY = 2
private const val MAX_QUERY = 100

internal fun searchQuery(q: String): String =
    q.trim().also {
        if (it.length !in MIN_QUERY..MAX_QUERY) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Query 2-100 characters", "bad_query")
        }
    }
