package nl.lijstr.catalog.read

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroup
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupSummary
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbSeason
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.catalog.order.EpisodeOrders
import nl.lijstr.catalog.sync.GenreStore
import nl.lijstr.catalog.sync.TitleStore
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Own context and database: the show's episodes and order change along the way.
@SpringBootTest(properties = ["lijstr.test.context=show-catalog"])
@Import(TestcontainersConfiguration::class)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class ShowCatalogTest(
    @Autowired private val dsl: DSLContext,
    @Autowired store: TitleStore,
    @Autowired genres: GenreStore,
) {
    private val mapper = ExternalApiConfiguration.snakeCaseMapper()
    private val tmdb = mockk<TmdbClient>()
    private val sync = CatalogSync(tmdb, store, genres) { }

    // Halfway through season 2 of the fixture.
    private val clock = Clock.fixed(Instant.parse("2025-02-10T12:00:00Z"), ZoneOffset.UTC)
    private val shows = ShowQueries(dsl)
    private val catalog = CatalogService(TitleMetaQueries(dsl), Discovery(dsl, tmdb), sync, shows, clock)
    private val showCatalog = ShowCatalogService(dsl, shows, TitleMetaQueries(dsl), sync)
    private val orders = EpisodeOrders(dsl, tmdb, sync)
    private val severance: Long
    private val haine: Long

    init {
        every { tmdb.enabled } returns true
        every { tmdb.movie(406) } returns mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java)
        every { tmdb.show(95396) } returns mapper.readValue(fixture("tmdb/tv-95396.json"), TmdbShow::class.java)
        every { tmdb.genres(any(), any()) } returns listOf(TmdbGenre(18, "Drama"), TmdbGenre(35, "Comedy"))
        val node = mapper.readTree(fixture("tmdb/tv-95396-seasons.json"))
        every { tmdb.seasons(95396, any()) } answers {
            secondArg<List<Int>>().mapNotNull { n ->
                node.get("season/$n")?.let { mapper.treeToValue(it, TmdbSeason::class.java) }
            }
        }
        val group = mapper.readValue(fixture("tmdb/episode-group-95396.json"), TmdbEpisodeGroup::class.java)
        every { tmdb.episodeGroups(95396) } returns
            listOf(TmdbEpisodeGroupSummary("grp-story", "Story order", 5, 2, 11, "test"))
        every { tmdb.episodeGroup("grp-story") } returns group
        every { tmdb.episodeGroup("nope") } returns null
        haine = catalog.ensureTitle(TitleKind.MOVIE, 406)
        severance = catalog.ensureTitle(TitleKind.SHOW, 95396)
    }

    @Test
    @Order(1)
    fun `show meta before the episode sync comes from the seasons and TMDB networks`() {
        val meta = catalog.listMeta(listOf(severance, haine), Lang.NL)
        val show = meta.titles.getValue(severance).show!!
        assertEquals("returning", show.status)
        assertEquals(listOf(2552), show.networks)
        assertEquals("aired", show.order)
        assertEquals(3, show.seasons)
        assertNull(show.nextEpisode)
        assertNull(meta.titles.getValue(haine).show)
        assertEquals("Apple TV", meta.networks.getValue(2552).name)
        assertEquals(listOf("Apple TV"), catalog.detail(severance, Lang.EN)!!.networks.map { it.name })
        assertNull(catalog.detail(haine, Lang.EN)!!.card.show)
        assertTrue(showCatalog.episodeSkeletons(listOf(severance)).isEmpty())
    }

    @Test
    @Order(2)
    fun `episodes sync on first ask, in aired order with the next one to air`() {
        val all = showCatalog.episodes(severance, Lang.NL)!!
        assertEquals("aired", all.order)
        assertEquals(19, all.episodes.size)
        assertEquals((1..9).map { 1 to it } + (1..10).map { 2 to it }, all.episodes.map { it.season to it.number })
        assertEquals(listOf(0, 1, 2, 3), all.seasons.map { it.number })
        // Specials aren't in the fixture's season data, so TMDB's count stands in.
        assertEquals(listOf(1, 9, 10, 0), all.seasons.map { it.episodes })
        // Synced once; the second ask reads.
        showCatalog.episodes(severance, Lang.NL)
        verify(exactly = 1) { tmdb.seasons(95396, any()) }
        assertNull(showCatalog.episodes(haine, Lang.NL))
        assertNull(showCatalog.episodes(Long.MAX_VALUE, Lang.NL))

        val show =
            catalog
                .listMeta(listOf(severance), Lang.NL)
                .titles
                .getValue(severance)
                .show!!
        assertEquals(2, show.seasons)
        val next = show.nextEpisode!!
        assertEquals(2 to 5, next.season to next.number)
        assertEquals(LocalDate.parse("2025-02-13"), next.airDate)
    }

    @Test
    @Order(3)
    fun `skeletons, airing and releases in a range`() {
        val skeletons = showCatalog.episodeSkeletons(listOf(severance, haine)).getValue(severance)
        assertEquals(19, skeletons.size)
        assertTrue(skeletons.none { it.special })
        assertEquals(mapOf(skeletons.first().id to severance), showCatalog.showsOf(listOf(skeletons.first().id, -1)))
        val seasons = showCatalog.seasonIds(listOf(severance, haine, -1))
        assertEquals(setOf(severance), seasons.keys)
        assertTrue(seasons.getValue(severance).keys.containsAll(listOf(1, 2)))
        assertEquals(emptyMap(), showCatalog.showsOf(emptyList()))
        assertEquals(emptyMap(), showCatalog.seasonIds(emptyList()))

        val s2e1 =
            dsl
                .select(
                    EPISODE.ID,
                ).from(
                    EPISODE,
                ).where(
                    EPISODE.TITLE_ID.eq(severance),
                    EPISODE.AIR_DATE.eq(LocalDate.parse("2025-01-16")),
                ).fetchSingle()
                .value1()!!
        val moment = OffsetDateTime.parse("2025-01-17T02:00:00Z")
        dsl
            .update(EPISODE)
            .set(EPISODE.AIR_INSTANT, moment)
            .where(EPISODE.ID.eq(s2e1))
            .execute()
        val airing = showCatalog.airing(LocalDate.parse("2025-01-16"), LocalDate.parse("2025-01-23"), listOf(severance))
        assertEquals(listOf(2 to 1, 2 to 2), airing.map { it.season to it.number })
        assertEquals(listOf(true, false), airing.map { it.premiere })
        assertEquals(moment.toInstant(), airing[0].airAt!!.toInstant())
        assertTrue(
            showCatalog.airing(LocalDate.parse("2025-01-16"), LocalDate.parse("2025-01-23"), emptyList()).isEmpty(),
        )

        val release =
            dsl
                .select(TITLE.RELEASE_DATE)
                .from(TITLE)
                .where(TITLE.ID.eq(haine))
                .fetchSingle()
                .value1()!!
        assertEquals(
            listOf(haine),
            showCatalog.releases(release.minusDays(1), release, listOf(haine, severance)).map {
                it.titleId
            },
        )
        assertTrue(showCatalog.releases(release.plusDays(1), release.plusDays(9), listOf(haine)).isEmpty())
        assertTrue(showCatalog.releases(release, release, emptyList()).isEmpty())
    }

    @Test
    @Order(4)
    fun `a picked episode group becomes the effective order and back`() {
        val groups = orders.groups(severance)
        assertEquals(listOf("story_arc"), groups.map { it.type })
        assertThrows<ApiException> { orders.apply(severance, "nope") }
        assertEquals(ErrorCode.NOT_FOUND, assertThrows<ApiException> { orders.groups(haine) }.errorCode)

        val picked = orders.apply(severance, "grp-story")
        assertEquals("Story order" to "grp-story", picked.order to picked.groupId)
        val eps = showCatalog.episodes(severance, Lang.NL)!!
        assertEquals("Story order", eps.order)
        // S2E2..10 aren't in the group; S1E6 opens part two.
        assertEquals(10, eps.episodes.size)
        assertEquals(listOf("Innie", "Outie"), eps.seasons.map { it.name })
        assertEquals(listOf(5, 5), eps.seasons.map { it.episodes })
        val skeleton = showCatalog.episodeSkeletons(listOf(severance)).getValue(severance)
        assertEquals((1..5).map { 1 to it } + (1..5).map { 2 to it }, skeleton.map { it.s to it.e })
        val meta =
            catalog
                .listMeta(listOf(severance), Lang.NL)
                .titles
                .getValue(severance)
                .show!!
        assertEquals("Story order" to 2, meta.order to meta.seasons)
        // S2E1 is in the past now; nothing in the group airs later.
        assertNull(meta.nextEpisode)

        orders.refresh(severance)
        assertEquals(10, showCatalog.episodes(severance, Lang.NL)!!.episodes.size)

        assertEquals("aired", orders.apply(severance, null).order)
        assertEquals(19, showCatalog.episodes(severance, Lang.NL)!!.episodes.size)
        orders.refresh(severance)
    }

    @Test
    @Order(5)
    fun `without TMDB the groups are empty and picking one is unavailable`() {
        every { tmdb.enabled } returns false
        assertTrue(orders.groups(severance).isEmpty())
        val e = assertThrows<ApiException> { orders.apply(severance, "grp-story") }
        assertEquals(CatalogSync.TMDB_OFF, e.reason)
        every { tmdb.enabled } returns true
    }
}
