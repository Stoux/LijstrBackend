package nl.lijstr.catalog.external.tmdb

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.PersonCard
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.MockedApi
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.read.PeopleSearchService
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount.once
import org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TmdbClientTest {
    private val mock = MockedApi("tmdb", "https://tmdb.test/3", ExternalApiConfiguration.snakeCaseMapper())
    private val client = TmdbClient(mock.api, "test-key")

    @Test
    fun `finds a movie by IMDb id`() {
        expect("/find/tt0113247", "find-la-haine.json", "external_source" to "imdb_id")
        val result = client.findByImdbId("tt0113247")
        assertEquals(listOf(406L), result.movieResults.map { it.id })
        assertEquals(emptyList(), result.tvResults)
    }

    @Test
    fun `no match is an empty result`() {
        expect("/find/tt0000000", "find-none.json")
        assertTrue(client.findByImdbId("tt0000000").movieResults.isEmpty())
    }

    @Test
    fun `movie details carry everything in one call`() {
        expect("/movie/406", "movie-406.json", "append_to_response" to MOVIE_APPENDS)
        val movie = assertNotNull(client.movie(406))

        assertEquals("La Haine", movie.originalTitle)
        assertEquals("fr", movie.originalLanguage)
        assertEquals("tt0113247", movie.externalIds?.imdbId)
        assertEquals(98, movie.runtime)
        assertEquals(listOf(18), movie.genres.map { it.id })
        assertEquals(
            "Vincent Cassel",
            movie.credits
                ?.cast
                ?.first()
                ?.name,
        )
        assertTrue(movie.credits!!.crew.any { it.job == "Director" })
        assertTrue(movie.videos!!.results.isNotEmpty())
        assertTrue(movie.images!!.logos.isNotEmpty())
        assertEquals(
            listOf(639),
            movie.watchProviders
                ?.results
                ?.get("NL")
                ?.flatrate
                ?.map { it.providerId },
        )
        val nl = movie.translations!!.translations.single { it.country == "NL" && it.language == "nl" }
        assertTrue(nl.data.overview!!.startsWith("Tijdens"))
        assertTrue(movie.releaseDates!!.results.any { it.country == "NL" })
    }

    @Test
    fun `show details for the cheap pass`() {
        expect("/tv/95396", "tv-95396.json", "append_to_response" to SHOW_APPENDS)
        val show = assertNotNull(client.show(95396))

        assertEquals("Severance", show.originalName)
        assertEquals("Returning Series", show.status)
        assertEquals(listOf(0, 1, 2, 3), show.seasons.map { it.seasonNumber })
        assertEquals("Dan Erickson", show.createdBy.single().name)
        assertEquals(
            "16",
            show.contentRatings!!
                .results
                .single { it.country == "NL" }
                .rating,
        )
        assertEquals("tt11280740", show.externalIds?.imdbId)
        assertNotNull(show.lastEpisodeToAir)
    }

    @Test
    fun `seasons come as appends, parsed per key`() {
        expect("/tv/95396", "tv-95396-seasons.json", "append_to_response" to "season/1,season/2")
        val seasons = client.seasons(95396, listOf(1, 2))

        assertEquals(listOf(1, 2), seasons.map { it.seasonNumber })
        assertEquals(9, seasons[0].episodes.size)
        assertEquals("Good News About Hell", seasons[0].episodes.first().name)
        assertEquals(10, seasons[1].episodes.size)
    }

    @Test
    fun `more than 20 seasons take more calls`() {
        val first = (1..20).joinToString(",") { "season/$it" }
        expectBody("/tv/1", """{"id":1}""", "append_to_response" to first)
        expectBody("/tv/1", """{"id":1}""", "append_to_response" to "season/21")
        assertEquals(emptyList(), client.seasons(1, (1..21).toList()))
        mock.server.verify()
    }

    @Test
    fun `changes collects all pages`() {
        val first = """{"page":1,"total_pages":2,"results":[{"id":1},{"id":2,"adult":true}]}"""
        expectBody("/movie/changes", first, "page" to "1")
        expectBody("/movie/changes", """{"page":2,"total_pages":2,"results":[{"id":3}]}""", "page" to "2")
        val ids = client.changes(TmdbKind.MOVIE, LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 12))
        assertEquals(listOf(1L, 3L), ids)
    }

    @Test
    fun `recorded changes page parses`() {
        expect("/tv/changes", "movie-changes.json", "start_date" to "2026-12-11")
        assertEquals(5, client.changes(TmdbKind.SHOW, LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 12)).size)
    }

    @Test
    fun `search is cached`() {
        mock.server
            .expect(once(), requestTo(startsWith("https://tmdb.test/3/search/multi")))
            .andRespond(withSuccess(fixture("tmdb/search-druk.json"), MediaType.APPLICATION_JSON))
        val first = client.search("Druk", TmdbClient.EN)
        val second = client.search(" druk ", TmdbClient.EN)

        assertEquals("Another Round", first.results.first().title)
        assertEquals(first, second)
        mock.server.verify()
    }

    @Test
    fun `people search is cached and leaves adult out`() {
        val body =
            """{"page":1,"total_pages":1,"results":[
            {"id":1,"name":"Ada Regisseur","known_for_department":"Directing","profile_path":"/ada.jpg",
             "known_for":[{"id":5,"media_type":"movie","title":"Zeemist"},{"id":6,"media_type":"tv","name":"Havenlicht"}]},
            {"id":2,"name":"Iemand Anders","adult":true}]}"""
        mock.server
            .expect(once(), requestTo(startsWith("https://tmdb.test/3/search/person?")))
            .andExpect(queryParam("language", TmdbClient.NL))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON))
        val search = PeopleSearchService(client)

        val people = search.people("Ada", Lang.NL)

        assertEquals(
            listOf(PersonCard(1, "Ada Regisseur", "/ada.jpg", "directing", listOf("Zeemist", "Havenlicht"))),
            people,
        )
        assertEquals(people, search.people(" ada ", Lang.NL))
        assertEquals(emptyList(), PeopleSearchService(TmdbClient(mock.api, "")).people("Ada", Lang.NL))
        mock.server.verify()
    }

    @Test
    fun `a person with credits is cached`() {
        mock.server
            .expect(once(), requestTo(startsWith("https://tmdb.test/3/person/1925?")))
            .andExpect(queryParam("append_to_response", "combined_credits"))
            .andRespond(withSuccess(fixture("tmdb/person-1925.json"), MediaType.APPLICATION_JSON))
        val person = assertNotNull(client.person(1925, TmdbClient.NL))
        assertEquals(person, client.person(1925, TmdbClient.NL))
        assertEquals("Vincent Cassel", person.name)
        assertTrue(person.combinedCredits.cast.any { it.id == 406L && it.mediaType == "movie" })
        mock.server.verify()
    }

    @Test
    fun `shelves are cached per path and language`() {
        mock.server
            .expect(once(), requestTo(startsWith("https://tmdb.test/3/trending/movie/week?")))
            .andExpect(queryParam("region", "NL"))
            .andRespond(withSuccess(fixture("tmdb/trending-movie.json"), MediaType.APPLICATION_JSON))
        val shelf = client.shelf("trending/movie/week", TmdbClient.NL)
        assertEquals(shelf, client.shelf("trending/movie/week", TmdbClient.NL))
        assertEquals(4, shelf.results.size)
        mock.server.verify()
    }

    @Test
    fun `genres in a language`() {
        expect("/genre/movie/list", "genre-movie-nl.json", "language" to TmdbClient.NL)
        assertEquals("Actie", client.genres(TmdbKind.MOVIE, TmdbClient.NL).first { it.id == 28 }.name)
    }

    @Test
    fun `refuses to call without a key`() {
        val off = TmdbClient(mock.api, "")
        assertFalse(off.enabled)
        assertThrows<IllegalStateException> { off.movie(1) }
    }

    private fun expect(
        path: String,
        file: String,
        vararg params: Pair<String, String>,
    ) = expectBody(path, fixture("tmdb/$file"), *params)

    private fun expectBody(
        path: String,
        body: String,
        vararg params: Pair<String, String>,
    ) {
        val expectation =
            mock.server
                .expect(requestTo(startsWith("https://tmdb.test/3$path?")))
                .andExpect(queryParam("api_key", "test-key"))
        params.forEach { (name, value) -> expectation.andExpect(queryParam(name, value)) }
        expectation.andRespond(withSuccess(body, MediaType.APPLICATION_JSON))
    }

    private companion object {
        const val COMMON = "credits,videos,images,watch/providers,external_ids,translations"
        const val MOVIE_APPENDS = "$COMMON,release_dates"
        const val SHOW_APPENDS = "$COMMON,content_ratings"
    }
}
