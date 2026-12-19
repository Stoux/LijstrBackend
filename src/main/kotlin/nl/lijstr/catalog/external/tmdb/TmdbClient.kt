package nl.lijstr.catalog.external.tmdb

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.catalog.external.ExternalApi
import org.springframework.web.util.UriBuilder
import tools.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration
import java.time.LocalDate

/**
 * TMDB v3. Details come with everything we store in one call (`append_to_response`); English is the
 * base language and the Dutch texts come from `translations`.
 */
class TmdbClient(
    private val api: ExternalApi,
    private val apiKey: String,
) {
    private val searchCache: Cache<String, TmdbPage<TmdbListItem>> = liveCache()
    private val peopleCache: Cache<String, TmdbPage<TmdbPersonHit>> = liveCache()
    private val personCache: Cache<String, TmdbPerson> = liveCache()
    private val groupListCache: Cache<Long, List<TmdbEpisodeGroupSummary>> = liveCache()
    private val groupCache: Cache<String, TmdbEpisodeGroup> = liveCache()

    val enabled: Boolean get() = apiKey.isNotBlank()

    fun findByImdbId(imdbId: String): TmdbFindResult =
        call { it.path("/find/{id}").queryParam("external_source", "imdb_id").build(imdbId) } ?: TmdbFindResult()

    fun movie(id: Long): TmdbMovie? =
        call {
            it
                .path("/movie/{id}")
                .details(MOVIE_APPENDS)
                .build(id)
        }

    /** The cheap show pass: details, counts, status and next episode, no episode lists. */
    fun show(id: Long): TmdbShow? =
        call {
            it
                .path("/tv/{id}")
                .details(SHOW_APPENDS)
                .build(id)
        }

    /** Full seasons with episodes, [MAX_APPENDS] seasons per call. */
    fun seasons(
        showId: Long,
        numbers: List<Int>,
    ): List<TmdbSeason> =
        numbers.chunked(MAX_APPENDS).flatMap { chunk ->
            val node: JsonNode =
                call {
                    it
                        .path("/tv/{id}")
                        .queryParam("language", EN)
                        .queryParam("append_to_response", chunk.joinToString(",") { n -> "season/$n" })
                        .build(showId)
                } ?: return@flatMap emptyList()
            chunk.mapNotNull { n -> node.get("season/$n")?.let { api.mapper.treeToValue(it, TmdbSeason::class.java) } }
        }

    /** Ids changed in [from]..[to] (TMDB allows up to 14 days), all pages. */
    fun changes(
        kind: TmdbKind,
        from: LocalDate,
        to: LocalDate,
    ): List<Long> {
        val ids = mutableListOf<Long>()
        var page = 1
        do {
            val result: TmdbPage<TmdbChange> =
                call {
                    it
                        .path("/${kind.path}/changes")
                        .queryParam("start_date", from)
                        .queryParam("end_date", to)
                        .queryParam("page", page)
                        .build()
                } ?: break
            result.results.filter { it.adult != true }.mapTo(ids) { it.id }
            page++
        } while (page <= result.totalPages)
        return ids
    }

    fun search(
        query: String,
        language: String,
        page: Int = 1,
    ): TmdbPage<TmdbListItem> =
        searchCache.get("$language|$page|${query.trim().lowercase()}") {
            call {
                it
                    .path("/search/multi")
                    .queryParam("query", query.trim())
                    .queryParam("language", language)
                    .queryParam("page", page)
                    .build()
            } ?: TmdbPage()
        }

    /** Actors, directors and other crew by name, most popular first, cached. */
    fun searchPeople(
        query: String,
        language: String,
    ): TmdbPage<TmdbPersonHit> =
        peopleCache.get("$language|${query.trim().lowercase()}") {
            call {
                it
                    .path("/search/person")
                    .queryParam("query", query.trim())
                    .queryParam("language", language)
                    .build()
            } ?: TmdbPage()
        }

    /** A person with their full filmography (`combined_credits`), cached; null for an unknown id. */
    fun person(
        personId: Long,
        language: String,
    ): TmdbPerson? =
        personCache.getIfPresent("$language|$personId")
            ?: call<TmdbPerson> {
                it
                    .path("/person/{id}")
                    .queryParam("language", language)
                    .queryParam("append_to_response", "combined_credits")
                    .build(personId)
            }?.also { personCache.put("$language|$personId", it) }

    /** A show's alternative episode orders (DVD, absolute, story arcs...), cached. */
    fun episodeGroups(showId: Long): List<TmdbEpisodeGroupSummary> =
        groupListCache.getIfPresent(showId)
            ?: call<TmdbEpisodeGroupList> { it.path("/tv/{id}/episode_groups").build(showId) }
                ?.results
                .orEmpty()
                .also { groupListCache.put(showId, it) }

    /** One episode group with its parts and episodes, cached; null for an unknown id. */
    fun episodeGroup(groupId: String): TmdbEpisodeGroup? =
        groupCache.getIfPresent(groupId)
            ?: call<TmdbEpisodeGroup> { it.path("/tv/episode_group/{id}").build(groupId) }
                ?.also { groupCache.put(groupId, it) }

    /** A TMDB list such as `trending/movie/week` or `movie/upcoming`, NL region, cached. */
    fun shelf(
        path: String,
        language: String,
        page: Int = 1,
    ): TmdbPage<TmdbListItem> =
        searchCache.get("shelf|$path|$language|$page") {
            call {
                it
                    .path("/$path")
                    .queryParam("language", language)
                    .queryParam("region", "NL")
                    .queryParam("page", page)
                    .build()
            } ?: TmdbPage()
        }

    fun genres(
        kind: TmdbKind,
        language: String,
    ): List<TmdbGenre> =
        call<TmdbGenreList> { it.path("/genre/${kind.path}/list").queryParam("language", language).build() }
            ?.genres
            .orEmpty()

    private inline fun <reified T : Any> call(noinline uri: (UriBuilder) -> URI): T? {
        check(enabled) { "TMDB_API_KEY is not set" }
        return api.get<T> { uri(it.queryParam("api_key", apiKey)) }
    }

    private fun UriBuilder.details(appends: String) =
        queryParam("language", EN)
            .queryParam("include_image_language", "nl,en,null")
            .queryParam("include_video_language", "nl,en,null")
            .queryParam("append_to_response", appends)

    companion object {
        const val EN = "en-US"
        const val NL = "nl-NL"

        /** TMDB's cap on `append_to_response` entries per call. */
        const val MAX_APPENDS = 20

        private const val COMMON_APPENDS = "credits,videos,images,watch/providers,external_ids,translations"
        private const val MOVIE_APPENDS = "$COMMON_APPENDS,release_dates"
        private const val SHOW_APPENDS = "$COMMON_APPENDS,content_ratings"
        private const val CACHE_SIZE = 2_000L
        private val CACHE_TTL = Duration.ofHours(6)

        private fun <K : Any, V : Any> liveCache(): Cache<K, V> =
            Caffeine
                .newBuilder()
                .maximumSize(CACHE_SIZE)
                .expireAfterWrite(CACHE_TTL)
                .build()
    }
}

enum class TmdbKind(
    val path: String,
) {
    MOVIE("movie"),
    SHOW("tv"),
}

data class TmdbPerson(
    val id: Long,
    val name: String,
    val biography: String? = null,
    val profilePath: String? = null,
    val combinedCredits: TmdbPersonCredits = TmdbPersonCredits(),
)

data class TmdbPersonCredits(
    val cast: List<TmdbListItem> = emptyList(),
    val crew: List<TmdbListItem> = emptyList(),
)
