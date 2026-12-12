package nl.lijstr.catalog.external.mdblist

import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.MockedApi
import nl.lijstr.catalog.external.fixture
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MdbListClientTest {
    private val mock = MockedApi("mdblist", "https://mdblist.test", ExternalApiConfiguration.snakeCaseMapper())
    private var now = Instant.parse("2026-12-12T22:00:00Z")
    private val clock =
        object : Clock() {
            override fun getZone() = ZoneOffset.UTC

            override fun withZone(zone: java.time.ZoneId) = this

            override fun instant() = now
        }

    @Test
    fun `batch lookup by TMDB id reads the critic scores`() {
        val client = MdbListClient(mock.api, "k", dailyBudget = 10, clock = clock)
        expectBatch("""{"ids":[406,496243]}""", remaining = "950")

        val scores = client.scores(MdbListKind.MOVIE, listOf(406, 496243))

        val haine = scores.single { it.tmdbId == 406L }
        assertEquals(84, haine.metacritic)
        assertEquals(96, haine.rottenTomatoes)
        assertEquals(BigDecimal("4.24"), haine.letterboxd)
        assertEquals("tt0113247", haine.imdbId)
        val parasite = scores.single { it.tmdbId == 496243L }
        assertNull(parasite.metacritic)
        assertEquals(9, client.remainingToday())
    }

    @Test
    fun `remaining follows MDBList when it reports less`() {
        val client = MdbListClient(mock.api, "k", dailyBudget = 10, clock = clock)
        expectBatch("""{"ids":[406]}""", remaining = "3")
        client.scores(MdbListKind.MOVIE, listOf(406))
        assertEquals(3, client.remainingToday())
    }

    @Test
    fun `stops at the daily budget and resets at midnight UTC`() {
        val client = MdbListClient(mock.api, "k", dailyBudget = 1, clock = clock)
        expectBatch("""{"ids":[406]}""")
        client.scores(MdbListKind.MOVIE, listOf(406))

        assertThrows<MdbListQuotaException> { client.scores(MdbListKind.MOVIE, listOf(1)) }

        now = Instant.parse("2026-12-13T00:00:01Z")
        assertEquals(1, client.remainingToday())
    }

    @Test
    fun `items without ids are skipped`() {
        assertNull(MdbListItem().toScores())
    }

    @Test
    fun `off without a key`() {
        assertFalse(MdbListClient(mock.api, "", 10).enabled)
    }

    private fun expectBatch(
        body: String,
        remaining: String? = null,
    ) {
        val headers = HttpHeaders()
        remaining?.let { headers.add("X-RateLimit-Remaining", it) }
        mock.server
            .expect(requestTo(startsWith("https://mdblist.test/tmdb/movie?")))
            .andExpect(method(HttpMethod.POST))
            .andExpect(queryParam("apikey", "k"))
            .andExpect(content().json(body))
            .andRespond(withSuccess(fixture("mdblist/batch-movies.json"), MediaType.APPLICATION_JSON).headers(headers))
    }
}
