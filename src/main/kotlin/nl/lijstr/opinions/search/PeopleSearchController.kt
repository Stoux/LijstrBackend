package nl.lijstr.opinions.search

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.PeopleSearch
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.langFor
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.text.Normalizer

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PersonHit(
    /** For the person page, `GET /people/{tmdbId}`. */
    val tmdbId: Long,
    val name: String,
    val profile: String?,
    /** acting, directing, writing... */
    val department: String?,
    val knownFor: List<String>,
)

data class PeopleResult(
    /** Lijstr users you can see: fellow members, and public profiles in public groups. */
    val users: List<UserRef>,
    /** Actors, directors and other crew, from TMDB. */
    val people: List<PersonHit>,
)

/** The Mensen tab of search. */
@RestController
@Tag(name = "films")
class PeopleSearchController(
    private val search: PeopleSearch,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val visibility: VisibilityService,
) {
    @GetMapping("/search/people")
    @Operation(operationId = "searchPeople", summary = "Lijstr users you can see, then actors and directors from TMDB")
    fun people(
        @RequestParam q: String,
    ): PeopleResult {
        val viewer = currentUsers.require().id
        val query = searchQuery(q)
        val people =
            search
                .people(query, users.langFor(viewer))
                .map { PersonHit(it.tmdbId, it.name, it.profile, it.department, it.knownFor) }
        return PeopleResult(visibleUsers(viewer, query), people)
    }

    private fun visibleUsers(
        viewer: Long,
        query: String,
    ): List<UserRef> {
        val groups = visibility.viewerGroups(viewer) + visibility.viewerGroups(null)
        val ids = groups.map { it.id }.distinct().flatMap { visibility.visibleMembers(viewer, it) }
        val needle = plain(query)
        return users.refs(ids).filter { needle in plain(it.displayName) || needle in plain(it.username) }
    }

    /** Without case and accents, so "zoe" finds "Zoë". */
    private fun plain(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()

    private companion object {
        val ACCENTS = Regex("\\p{M}+")
    }
}
