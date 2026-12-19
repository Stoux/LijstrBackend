package nl.lijstr.catalog.read

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.PeopleSearch
import nl.lijstr.catalog.PersonCard
import nl.lijstr.catalog.external.tmdb.TmdbClient
import org.springframework.stereotype.Service

@Service
class PeopleSearchService(
    private val tmdb: TmdbClient,
) : PeopleSearch {
    override fun people(
        query: String,
        lang: Lang,
    ): List<PersonCard> {
        if (query.isBlank() || !tmdb.enabled) return emptyList()
        return tmdb
            .searchPeople(query, if (lang == Lang.NL) TmdbClient.NL else TmdbClient.EN)
            .results
            .filter { it.adult != true }
            .map { person ->
                PersonCard(
                    person.id,
                    person.name,
                    person.profilePath,
                    person.knownForDepartment?.lowercase(),
                    person.knownFor.mapNotNull { it.title ?: it.name },
                )
            }
    }
}
