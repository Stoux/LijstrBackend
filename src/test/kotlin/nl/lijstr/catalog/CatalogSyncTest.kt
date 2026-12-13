package nl.lijstr.catalog

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbFindResult
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbListItem
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbPage
import nl.lijstr.catalog.external.tmdb.TmdbSeason
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.catalog.sync.GenreStore
import nl.lijstr.catalog.sync.TitleStore
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.CREDIT
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.GENRE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest
@Import(TestcontainersConfiguration::class)
class CatalogSyncTest(
    @Autowired store: TitleStore,
    @Autowired genres: GenreStore,
    @Autowired private val dsl: DSLContext,
) {
    private val mapper = ExternalApiConfiguration.snakeCaseMapper()
    private val tmdb = mockk<TmdbClient>()
    private val events = mutableListOf<Any>()
    private val sync = CatalogSync(tmdb, store, genres) { events += it }

    init {
        every { tmdb.enabled } returns true
        every { tmdb.movie(406) } returns mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java)
        every { tmdb.movie(496243) } returns mapper.readValue(fixture("tmdb/movie-496243.json"), TmdbMovie::class.java)
        every { tmdb.movie(1) } returns null
        every { tmdb.show(95396) } returns mapper.readValue(fixture("tmdb/tv-95396.json"), TmdbShow::class.java)
        every { tmdb.genres(any(), TmdbClient.NL) } returns listOf(TmdbGenre(18, "Drama"), TmdbGenre(35, "Komedie"))
        every { tmdb.genres(any(), TmdbClient.EN) } returns listOf(TmdbGenre(18, "Drama"), TmdbGenre(35, "Comedy"))
    }

    @Test
    fun `stores a movie under the preferred id and keeps it on refresh`() {
        val id = assertNotNull(sync.syncMovie(406, preferredId = 1406))
        assertEquals(1406L, id)
        // Syncs don't announce themselves; the caller batches.
        assertEquals(emptyList(), events)
        sync.announce(setOf(id, 2L))
        sync.announce(emptySet())
        assertEquals(listOf<Any>(TitlesRefreshed(setOf(id, 2L))), events)
        assertEquals(id, sync.syncMovie(406, preferredId = 9999))

        val title = dsl.selectFrom(TITLE).where(TITLE.ID.eq(id)).fetchSingle()
        assertEquals("movie", title.kind)
        assertEquals("16", title.nlCertification)
        assertEquals(3.toShort(), title.refreshTier)
        assertNotNull(title.refreshedAt)
        val texts = dsl.selectFrom(TITLE_TEXT).where(TITLE_TEXT.TITLE_ID.eq(id)).fetchMap(TITLE_TEXT.LANG)
        assertEquals("La Haine", texts.getValue("nl").title)
        assertTrue(texts.getValue("nl").overview!!.startsWith("Tijdens"))
        assertTrue(dsl.fetchCount(CREDIT, CREDIT.TITLE_ID.eq(id)) > 12)
        assertEquals(7, dsl.fetchCount(TITLE_PROVIDER, TITLE_PROVIDER.TITLE_ID.eq(id)))
        assertEquals(
            "Komedie",
            dsl
                .select(GENRE.NAME_NL)
                .from(GENRE)
                .where(GENRE.ID.eq(35))
                .fetchSingle()
                .value1(),
        )

        // An old Dutch title survives a refresh when TMDB has none.
        val nl = TITLE_TEXT.TITLE_ID.eq(id).and(TITLE_TEXT.LANG.eq("nl"))
        dsl
            .update(TITLE_TEXT)
            .set(TITLE_TEXT.TITLE, "De Haat")
            .where(nl)
            .execute()
        sync.syncMovie(406)
        assertEquals(
            "De Haat",
            dsl
                .select(TITLE_TEXT.TITLE)
                .from(TITLE_TEXT)
                .where(nl)
                .fetchSingle()
                .value1(),
        )
    }

    @Test
    fun `a provider is news only when it shows up on a title we had, gone ones go`() {
        val id = assertNotNull(sync.syncMovie(496243))
        val rows = TITLE_PROVIDER.TITLE_ID.eq(id)
        val total = dsl.fetchCount(TITLE_PROVIDER, rows)
        assertTrue(total > 1)
        // a new title brings its providers along: not news
        assertEquals(total, dsl.fetchCount(TITLE_PROVIDER, rows.and(TITLE_PROVIDER.FIRST_SEEN_AT.isNull)))
        val dropped =
            dsl
                .selectFrom(TITLE_PROVIDER)
                .where(rows)
                .limit(1)
                .fetchSingle()
        dsl
            .deleteFrom(TITLE_PROVIDER)
            .where(rows, TITLE_PROVIDER.PROVIDER_ID.eq(dropped.providerId), TITLE_PROVIDER.OFFER.eq(dropped.offer))
            .execute()
        dsl
            .insertInto(TITLE_PROVIDER)
            .set(TITLE_PROVIDER.TITLE_ID, id)
            .set(TITLE_PROVIDER.PROVIDER_ID, dropped.providerId)
            .set(TITLE_PROVIDER.OFFER, if (dropped.offer == "rent") "buy" else "rent")
            .onConflictDoNothing()
            .execute()

        sync.syncMovie(496243)

        val fresh = dsl.selectFrom(TITLE_PROVIDER).where(rows, TITLE_PROVIDER.FIRST_SEEN_AT.isNotNull).fetch()
        assertEquals(listOf(dropped.providerId to dropped.offer), fresh.map { it.providerId to it.offer })
        assertEquals(total, dsl.fetchCount(TITLE_PROVIDER, rows))
    }

    @Test
    fun `a translated title wins`() {
        val id = assertNotNull(sync.syncMovie(496243))
        val texts = dsl.selectFrom(TITLE_TEXT).where(TITLE_TEXT.TITLE_ID.eq(id)).fetchMap(TITLE_TEXT.LANG)
        assertEquals("Parasite", texts.getValue("nl").title)
        assertEquals(
            "기생충",
            dsl
                .select(TITLE.ORIGINAL_TITLE)
                .from(TITLE)
                .where(TITLE.ID.eq(id))
                .fetchSingle()
                .value1(),
        )
    }

    @Test
    fun `unknown TMDB id is null`() {
        assertNull(sync.syncMovie(1))
    }

    @Test
    fun `ensureTitle reuses what's there and pulls in what isn't`() {
        val show = sync.ensureTitle(TitleKind.SHOW, 95396)
        assertEquals(show, sync.ensureTitle(TitleKind.SHOW, 95396))
        // Other tests in this class may have stored it already; either way TMDB is asked at most once.
        verify(atMost = 1) { tmdb.show(95396) }
        // At most one event, and only for the call that pulled it in.
        assertTrue(events.size <= 1)
        assertEquals(sync.ensureTitle(TitleKind.MOVIE, 406), sync.ensureTitle(TitleKind.MOVIE, 406))
        val error = assertThrows<ApiException> { sync.ensureTitle(TitleKind.MOVIE, 1) }
        assertEquals(ErrorCode.NOT_FOUND, error.errorCode)
    }

    @Test
    fun `show cheap pass then episodes, TVmaze dates kept`() {
        val id = assertNotNull(sync.syncShow(95396))
        assertEquals(4, dsl.fetchCount(SEASON, SEASON.TITLE_ID.eq(id)))
        assertEquals(0, dsl.fetchCount(EPISODE, EPISODE.TITLE_ID.eq(id)))

        val node = mapper.readTree(fixture("tmdb/tv-95396-seasons.json"))
        val seasons =
            listOf(
                1,
                2,
            ).map { mapper.treeToValue(node.get("season/$it") as JsonNode, TmdbSeason::class.java) }
        every { tmdb.seasons(95396, listOf(1, 2)) } returns seasons
        sync.syncEpisodes(id, 95396, listOf(1, 2))
        assertEquals(19, dsl.fetchCount(EPISODE, EPISODE.TITLE_ID.eq(id)))

        val seasonOne = dsl.select(SEASON.ID).from(SEASON).where(SEASON.TITLE_ID.eq(id), SEASON.NUMBER.eq(1))
        val pilot = EPISODE.SEASON_ID.`in`(seasonOne).and(EPISODE.NUMBER.eq(1))
        // TMDB's own scores: a season's from the show, an episode's with its votes; 0 = none
        assertEquals(
            listOf(null, BigDecimal("8.4"), BigDecimal("8.0"), null),
            dsl
                .select(
                    SEASON.TMDB_RATING,
                ).from(SEASON)
                .where(SEASON.TITLE_ID.eq(id))
                .orderBy(SEASON.NUMBER)
                .fetch(SEASON.TMDB_RATING),
        )
        val pilotScore =
            dsl
                .select(EPISODE.TMDB_RATING, EPISODE.TMDB_VOTES)
                .from(EPISODE)
                .where(pilot)
                .fetchSingle()
        assertEquals(BigDecimal("8.2") to 179, pilotScore.value1() to pilotScore.value2())
        val nlDate = LocalDate.of(2022, 2, 18)
        dsl
            .update(EPISODE)
            .set(EPISODE.AIR_DATE, nlDate)
            .set(EPISODE.AIR_DATE_TVMAZE, true)
            .where(pilot)
            .execute()
        sync.syncEpisodes(id, 95396, listOf(1, 2))
        assertEquals(
            nlDate,
            dsl
                .select(EPISODE.AIR_DATE)
                .from(EPISODE)
                .where(pilot)
                .fetchSingle()
                .value1(),
        )
        assertNotNull(
            dsl
                .select(TITLE.EPISODES_SYNCED_AT)
                .from(TITLE)
                .where(TITLE.ID.eq(id))
                .fetchSingle()
                .value1(),
        )
    }

    @Test
    fun `find and candidates`() {
        every { tmdb.findByImdbId("tt0113247") } returns TmdbFindResult(listOf(TmdbListItem(406)))
        every { tmdb.findByImdbId("tt0") } returns TmdbFindResult()
        assertEquals(406L, sync.findMovieByImdb("tt0113247"))
        assertNull(sync.findMovieByImdb("tt0"))

        every { tmdb.search("Concert", TmdbClient.EN) } returns
            TmdbPage(
                results =
                    listOf(
                        TmdbListItem(1, mediaType = "movie", title = "Concert", releaseDate = "2019-01-01"),
                        TmdbListItem(2, mediaType = "tv", name = "Concert"),
                        TmdbListItem(3, mediaType = "movie", title = "Concert", releaseDate = "2020-05-01"),
                    ),
            )
        assertEquals(listOf(3L, 1L), sync.movieCandidates("Concert", 2020).map { it.tmdbId })
    }
}
