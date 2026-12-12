package nl.lijstr.catalog.jobs

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.imdb.ImdbDatasets
import nl.lijstr.catalog.external.imdb.ImdbEpisode
import nl.lijstr.catalog.external.imdb.ImdbRating
import nl.lijstr.catalog.external.mdblist.MdbListClient
import nl.lijstr.catalog.external.mdblist.MdbListQuotaException
import nl.lijstr.catalog.external.mdblist.MdbListScores
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbKind
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbSeason
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.catalog.external.tvmaze.TvmazeClient
import nl.lijstr.catalog.external.tvmaze.TvmazeEpisode
import nl.lijstr.catalog.external.tvmaze.TvmazeShow
import nl.lijstr.catalog.order.EpisodeOrders
import nl.lijstr.catalog.sync.GenreStore
import nl.lijstr.catalog.sync.TitleStore
import nl.lijstr.platform.jobs.JobRuns
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.JOB_RUN
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Own context, so its own empty database.
@SpringBootTest(properties = ["lijstr.test.context=catalog-jobs"])
@Import(TestcontainersConfiguration::class)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class CatalogJobsTest(
    @Autowired private val dsl: DSLContext,
    @Autowired store: TitleStore,
    @Autowired genres: GenreStore,
    @Autowired private val runs: JobRuns,
) {
    private val mapper = ExternalApiConfiguration.snakeCaseMapper()
    private val tmdb = mockk<TmdbClient>(relaxed = true)
    private val events = mutableListOf<Any>()
    private val sync = CatalogSync(tmdb, store, genres) { events += it }
    private val haine = mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java)
    private val severance = mapper.readValue(fixture("tmdb/tv-95396.json"), TmdbShow::class.java)

    init {
        every { tmdb.enabled } returns true
        every { tmdb.movie(406) } returns haine
        every { tmdb.show(95396) } returns severance
        every { tmdb.genres(any(), any()) } returns
            listOf(TmdbGenre(18, "Drama"), TmdbGenre(9648, "Mystery"), TmdbGenre(10765, "Sci-Fi"))
        val node = mapper.readTree(fixture("tmdb/tv-95396-seasons.json"))
        every { tmdb.seasons(95396, any()) } returns
            listOf(1, 2).map { mapper.treeToValue(node.get("season/$it") as JsonNode, TmdbSeason::class.java) }
    }

    @Test
    @Order(1)
    fun `tmdb refresh takes due and changed titles`() {
        assertNotNull(sync.syncMovie(406))
        assertNotNull(sync.syncShow(95396))
        val job = TmdbRefreshJob(dsl, tmdb, sync)
        every { tmdb.changes(TmdbKind.MOVIE, any(), any()) } returns listOf(406L)
        every { tmdb.changes(TmdbKind.SHOW, any(), any()) } returns emptyList()

        // Just refreshed: nothing due, and today's change is already in.
        assertEquals(0, job.run()["refreshed"])

        job.clock = Clock.fixed(Instant.now().plusSeconds(DAYS_40), ZoneOffset.UTC)
        val summary = job.run()
        assertEquals(1, summary["changed"])
        assertEquals(2, summary["refreshed"])
        assertEquals(
            2,
            events
                .filterIsInstance<TitlesRefreshed>()
                .single()
                .titleIds.size,
        )

        every { tmdb.enabled } returns false
        assertEquals("no TMDB key", job.run()["skipped"])
        every { tmdb.enabled } returns true
    }

    @Test
    @Order(2)
    fun `episode sync fills shows without episodes`() {
        val job = EpisodeSyncJob(dsl, sync, EpisodeOrders(dsl, tmdb, sync))
        assertEquals(1, job.run()["shows"])
        assertEquals(19, dsl.fetchCount(EPISODE))
        assertEquals(0, job.run()["shows"])
    }

    @Test
    @Order(3)
    fun `imdb ratings match episodes and keep history`() {
        val datasets = mockk<ImdbDatasets>()
        val consumer = slot<(ImdbEpisode) -> Unit>()
        every { datasets.episodes(setOf("tt11280740"), capture(consumer)) } answers {
            consumer.captured(ImdbEpisode("tt11650328", "tt11280740", 1, 1))
        }
        val ratings = slot<(ImdbRating) -> Unit>()
        var haineRating = BigDecimal("8.1")
        every { datasets.ratings(capture(ratings)) } answers {
            ratings.captured(ImdbRating("tt0113247", haineRating, 210_000))
            ratings.captured(ImdbRating("tt11650328", BigDecimal("8.0"), 9_000))
            ratings.captured(ImdbRating("tt9999999", BigDecimal("5.0"), 10))
        }
        val job = ImdbRatingsJob(dsl, datasets) { events += it }

        assertEquals(mapOf("episodeIds" to 1, "titles" to 1, "episodes" to 1, "history" to 2), job.run())
        // A move under 0.1 updates the value without history; the next one of 0.1 writes history.
        haineRating = BigDecimal("8.15")
        assertEquals(mapOf("episodeIds" to 0, "titles" to 1, "episodes" to 0, "history" to 0), job.run())
        haineRating = BigDecimal("8.3")
        assertEquals(1, job.run()["history"])
        val stored =
            dsl
                .select(TITLE.IMDB_RATING)
                .from(TITLE)
                .where(TITLE.IMDB_ID.eq("tt0113247"))
                .fetchSingle()
        assertEquals(BigDecimal("8.3"), stored.value1())
        assertEquals(3, dsl.fetchCount(SCORE_HISTORY, SCORE_HISTORY.SOURCE.eq("imdb")))
    }

    @Test
    @Order(4)
    fun `mdblist scores within budget`() {
        val client = mockk<MdbListClient>()
        every { client.enabled } returns true
        every { client.remainingToday() } returns 1
        every { client.scores(any(), any()) } answers {
            secondArg<List<Long>>().filter { it == 406L }.map {
                MdbListScores(
                    406,
                    "tt0113247",
                    84,
                    96,
                    BigDecimal("4.24"),
                )
            }
        }
        val job = MdbListJob(dsl, client) { events += it }

        val first = job.run()
        assertEquals(2, first["looked"])
        assertEquals(3, first["changed"])
        assertEquals(
            84.toShort(),
            dsl
                .select(TITLE.METACRITIC)
                .from(TITLE)
                .where(TITLE.TMDB_ID.eq(406))
                .fetchSingle()
                .value1(),
        )
        assertEquals(0, job.run()["looked"])

        job.clock = Clock.fixed(Instant.now().plusSeconds(DAYS_40), ZoneOffset.UTC)
        every { client.scores(any(), any()) } throws MdbListQuotaException()
        assertEquals(0, job.run()["looked"])
        every { client.enabled } returns false
        assertEquals("no MDBList key", job.run()["skipped"])
    }

    @Test
    @Order(5)
    fun `tvmaze dates win for airing shows`() {
        dsl
            .update(TITLE)
            .set(TITLE.REFRESH_TIER, 1.toShort())
            .where(TITLE.KIND.eq("show"))
            .execute()
        val client = mockk<TvmazeClient>()
        every { client.lookupByImdb("tt11280740") } returns TvmazeShow(44933, "Severance")
        every { client.episodes(44933) } returns
            listOf(
                TvmazeEpisode(1, 1, 1, airdate = "2022-02-18", airtime = "", airstamp = "2022-02-18T12:00:00+00:00"),
                TvmazeEpisode(2, 1, null, airdate = "2022-01-01"),
            )
        val job = TvmazeJob(dsl, client) { events += it }

        assertEquals(mapOf("shows" to 1, "mapped" to 1, "episodes" to 1), job.run())
        assertEquals(
            1,
            events
                .filterIsInstance<TitlesRefreshed>()
                .single()
                .titleIds.size,
        )
        assertEquals(mapOf("shows" to 1, "mapped" to 0, "episodes" to 0), job.run())
        val pilot =
            dsl
                .select(EPISODE.AIR_DATE, EPISODE.AIR_INSTANT, EPISODE.AIR_DATE_TVMAZE)
                .from(EPISODE)
                .join(SEASON)
                .on(SEASON.ID.eq(EPISODE.SEASON_ID))
                .where(SEASON.NUMBER.eq(1), EPISODE.NUMBER.eq(1))
                .fetchSingle()
        assertEquals(LocalDate.of(2022, 2, 18), pilot.value1())
        assertNull(pilot.value2())
        assertTrue(pilot.value3()!!)
    }

    @Test
    @Order(6)
    fun `job runs are recorded, failures too`() {
        assertEquals(mapOf("n" to 1), runs.record("test-ok") { mapOf("n" to 1) })
        assertNull(runs.record("test-fail") { error("boom") })
        val rows =
            dsl
                .selectFrom(JOB_RUN)
                .where(JOB_RUN.JOB.startsWith("test-"))
                .orderBy(JOB_RUN.ID)
                .fetch()
        assertEquals(listOf("succeeded", "failed"), rows.map { it.status })
        assertEquals("boom", rows[1].error)
        assertTrue(rows[0].summary.data().contains("\"n\""))
        assertTrue(rows.all { it.finishedAt!!.isAfter(OffsetDateTime.now().minusMinutes(1)) })
    }

    private companion object {
        const val DAYS_40 = 40L * 24 * 3600
    }
}
