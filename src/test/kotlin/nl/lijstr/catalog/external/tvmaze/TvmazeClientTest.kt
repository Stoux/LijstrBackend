package nl.lijstr.catalog.external.tvmaze

import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.MockedApi
import nl.lijstr.catalog.external.fixture
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TvmazeClientTest {
    private val mock = MockedApi("tvmaze", "https://tvmaze.test", ExternalApiConfiguration.plainMapper())
    private val client = TvmazeClient(mock.api)

    @Test
    fun `looks a show up by IMDb id`() {
        expect("/lookup/shows?imdb=tt11280740", "lookup-severance.json")
        val show = assertNotNull(client.lookupByImdb("tt11280740"))
        assertEquals(44933, show.id)
        assertNull(show.network)
        assertEquals("Apple TV", show.webChannel?.name)
        assertEquals(371980, show.externals.thetvdb)
    }

    @Test
    fun `unknown show is null`() {
        mock.server.expect(requestTo("https://tvmaze.test/lookup/shows?thetvdb=1")).andRespond(withResourceNotFound())
        assertNull(client.lookupByTvdb(1))
    }

    @Test
    fun `streaming episodes keep the advertised date and no time`() {
        expect("/shows/44933/episodes?specials=1", "episodes-severance.json")
        val episodes = client.episodes(44933)

        val pilot = episodes.first { it.season == 1 && it.number == 1 }
        assertEquals(TvmazeAiring(LocalDate.of(2022, 2, 18), null), pilot.airing())
    }

    @Test
    fun `broadcasts land on the Amsterdam date of the airstamp`() {
        val episode =
            TvmazeEpisode(1, 8, 12, airdate = "2013-09-22", airtime = "21:00", airstamp = "2013-09-23T01:00:00+00:00")
        assertEquals(TvmazeAiring(LocalDate.of(2013, 9, 23), Instant.parse("2013-09-23T01:00:00Z")), episode.airing())
        assertNull(TvmazeEpisode(2, 1, null, airdate = "").airing())
    }

    @Test
    fun `updates of the last day`() {
        expect("/updates/shows?since=day", "updates.json")
        assertEquals(5, client.updatedToday().size)
    }

    private fun expect(
        pathAndQuery: String,
        file: String,
    ) {
        mock.server
            .expect(requestTo("https://tvmaze.test$pathAndQuery"))
            .andRespond(withSuccess(fixture("tvmaze/$file"), MediaType.APPLICATION_JSON))
    }
}
