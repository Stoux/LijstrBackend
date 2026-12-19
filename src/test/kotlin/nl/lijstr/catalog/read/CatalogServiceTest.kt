package nl.lijstr.catalog.read

import io.mockk.every
import io.mockk.mockk
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbListItem
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbPage
import nl.lijstr.catalog.external.tmdb.TmdbPerson
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.catalog.sync.GenreStore
import nl.lijstr.catalog.sync.TitleStore
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.math.BigDecimal
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Own context, so its own database with just these titles.
@SpringBootTest(properties = ["lijstr.test.context=catalog-service"])
@Import(TestcontainersConfiguration::class)
class CatalogServiceTest(
    @Autowired private val dsl: DSLContext,
    @Autowired store: TitleStore,
    @Autowired genres: GenreStore,
) {
    private val mapper = ExternalApiConfiguration.snakeCaseMapper()
    private val tmdb = mockk<TmdbClient>()
    private val sync = CatalogSync(tmdb, store, genres) { }
    private val catalog =
        CatalogService(TitleMetaQueries(dsl), Discovery(dsl, tmdb), sync, ShowQueries(dsl), Clock.systemUTC())
    private val haine: Long
    private val parasite: Long
    private val severance: Long

    init {
        every { tmdb.enabled } returns true
        every { tmdb.movie(406) } returns mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java)
        every { tmdb.movie(496243) } returns mapper.readValue(fixture("tmdb/movie-496243.json"), TmdbMovie::class.java)
        every { tmdb.show(95396) } returns mapper.readValue(fixture("tmdb/tv-95396.json"), TmdbShow::class.java)
        every { tmdb.genres(any(), TmdbClient.NL) } returns listOf(TmdbGenre(18, "Drama"), TmdbGenre(35, "Komedie"))
        every { tmdb.genres(any(), TmdbClient.EN) } returns listOf(TmdbGenre(18, "Drama"), TmdbGenre(35, "Comedy"))
        haine = catalog.ensureTitle(TitleKind.MOVIE, 406)
        parasite = catalog.ensureTitle(TitleKind.MOVIE, 496243)
        severance = catalog.ensureTitle(TitleKind.SHOW, 95396)
    }

    @Test
    fun `list metadata with the maps the rows point into`() {
        val meta = catalog.listMeta(listOf(haine, parasite, severance, 999_999), Lang.NL)

        assertEquals(setOf(haine, parasite, severance), meta.titles.keys)
        val film = meta.titles.getValue(haine)
        assertEquals("La Haine" to null, film.title to film.subtitle)
        assertEquals(TitleKind.MOVIE to 1995, film.kind to film.year)
        assertEquals(listOf(18), film.genres)
        assertEquals(listOf(639), film.providers)
        assertTrue(film.backdrop!!.startsWith("/"))
        assertEquals("Mathieu Kassovitz", meta.people[film.people.first()])
        // Director plus top 8 cast; Kassovitz also acts, so he may count once.
        assertTrue(film.people.size in 8..9)
        assertEquals("Komedie", meta.genres[35])
        assertEquals("CineMember", meta.providers.getValue(639).name)
        assertEquals("Parasite" to "기생충", meta.titles.getValue(parasite).let { it.title to it.subtitle })
        assertTrue(catalog.listMeta(emptyList(), Lang.EN).titles.isEmpty())
    }

    @Test
    fun `refresh, and rematch to another TMDB movie and back`() {
        assertTrue(sync.refresh(haine))
        val taken = assertThrows<ApiException> { sync.rematch(parasite, 406) }
        assertEquals(CatalogSync.TMDB_TAKEN, taken.reason)
        assertEquals(parasite, sync.existing(TitleKind.MOVIE, 496243))

        val other = mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java).copy(id = 4_060_000)
        every { tmdb.movie(4_060_000) } returns other
        assertEquals(406, sync.rematch(haine, 4_060_000))
        assertEquals(haine, sync.existing(TitleKind.MOVIE, 4_060_000))
        assertEquals(null, sync.existing(TitleKind.MOVIE, 406))
        assertEquals(4_060_000, sync.rematch(haine, 406))
        assertEquals(406, sync.rematch(haine, 406))
        assertThrows<ApiException> { sync.rematch(severance, 1) }
        assertThrows<ApiException> { sync.refresh(-1) }
    }

    @Test
    fun `detail for the title page`() {
        val detail = assertNotNull(catalog.detail(haine, Lang.NL))

        assertEquals("La Haine", detail.originalTitle)
        assertEquals("fr", detail.originalLanguage)
        assertTrue(detail.overview!!.startsWith("Tijdens"))
        assertEquals("How far you fall doesn't matter, it's how you land…", detail.tagline)
        assertEquals("16", detail.certification)
        assertEquals(12, detail.cast.size)
        assertEquals("Vincent Cassel", detail.cast.first().name)
        assertEquals("director", detail.crew.first().job)
        assertEquals(setOf("flatrate", "rent", "buy"), detail.providers.map { it.offer }.toSet())
        assertTrue(detail.videos.isNotEmpty())
        assertEquals(listOf("Drama"), detail.genres.map { it.name })
        assertNull(detail.imdb)
        assertNull(catalog.detail(999_999, Lang.NL))
    }

    @Test
    fun `local search over original and translated titles`() {
        assertEquals(listOf(haine), catalog.search("haine", Lang.NL).map { it.id })
        assertEquals(listOf(parasite), catalog.search("기생충", Lang.EN).map { it.id })
        assertEquals(listOf(parasite), catalog.search("Parasit", Lang.EN, TitleKind.MOVIE).map { it.id })
        assertEquals(listOf(severance), catalog.search("severence", Lang.EN).map { it.id })
        assertTrue(catalog.search("severance", Lang.EN, TitleKind.MOVIE).isEmpty())
        assertTrue(catalog.search("  ", Lang.EN).isEmpty())
    }

    @Test
    fun `tmdb search and shelves know our ids`() {
        every { tmdb.search("haine", TmdbClient.NL) } returns
            TmdbPage(
                results =
                    listOf(
                        TmdbListItem(
                            406,
                            mediaType = "movie",
                            title = "La Haine",
                            originalTitle = "La Haine",
                            releaseDate = "1995-05-31",
                        ),
                        TmdbListItem(1, mediaType = "person", name = "Someone"),
                        TmdbListItem(2, mediaType = "tv", name = "Haine", originalName = "Haine"),
                    ),
            )
        val hits = catalog.searchTmdb("haine", Lang.NL)
        assertEquals(listOf(406L to haine, 2L to null), hits.map { it.tmdbId to it.id })
        assertEquals(listOf(406L), catalog.searchTmdb("haine", Lang.NL, TitleKind.MOVIE).map { it.tmdbId })
        assertTrue(catalog.searchTmdb(" ", Lang.NL).isEmpty())

        every { tmdb.shelf("tv/on_the_air", TmdbClient.EN) } returns
            TmdbPage(
                results =
                    listOf(
                        TmdbListItem(
                            95396,
                            name = "Severance",
                            originalName = "Severance",
                            firstAirDate = "2022-02-17",
                        ),
                    ),
            )
        val shelf = catalog.shelf(Shelf.UPCOMING, TitleKind.SHOW, Lang.EN).single()
        assertEquals(Triple(severance, "Severance", 2022), Triple(shelf.id, shelf.title, shelf.year))
    }

    @Test
    fun `person credits live, english bio as fallback`() {
        val nl = mapper.readValue(fixture("tmdb/person-1925.json"), TmdbPerson::class.java)
        every { tmdb.person(1925, TmdbClient.NL) } returns nl
        every { tmdb.person(1925, TmdbClient.EN) } returns nl.copy(biography = "French actor.")
        every { tmdb.person(1, any()) } returns null

        val person = assertNotNull(catalog.person(1925, Lang.NL))
        assertEquals("French actor.", person.bio)
        assertEquals(haine, person.credits.single { it.tmdbId == 406L }.id)
        val stored =
            dsl
                .select(PERSON.ID)
                .from(PERSON)
                .where(PERSON.TMDB_ID.eq(1925))
                .fetchOne(PERSON.ID)
        assertNotNull(stored)
        assertEquals(stored, person.personId)
        assertTrue(person.credits.zipWithNext().all { (a, b) -> (a.year ?: 0) >= (b.year ?: 0) })
        assertNull(catalog.person(1, Lang.NL))
    }

    @Test
    fun `external timeline, newest first, scores with their previous value`() {
        val now = OffsetDateTime.now()
        dsl
            .update(TITLE)
            .set(TITLE.IMDB_RATING, BigDecimal("8.1"))
            .where(TITLE.ID.eq(parasite))
            .execute()
        listOf("8.0" to 3L, "8.1" to 2L).forEach { (v, daysAgo) ->
            dsl
                .insertInto(SCORE_HISTORY)
                .set(SCORE_HISTORY.TITLE_ID, parasite)
                .set(SCORE_HISTORY.SOURCE, "imdb")
                .set(SCORE_HISTORY.VALUE, BigDecimal(v))
                .set(SCORE_HISTORY.AT, now.minusDays(daysAgo))
                .execute()
        }
        dsl
            .insertInto(FIELD_HISTORY)
            .set(FIELD_HISTORY.TITLE_ID, parasite)
            .set(FIELD_HISTORY.FIELD, "title")
            .set(FIELD_HISTORY.OLD_VALUE, "Gisaengchung")
            .set(FIELD_HISTORY.NEW_VALUE, "Parasite")
            .set(FIELD_HISTORY.AT, now.minusDays(1))
            .execute()

        val rows = catalog.timeline(parasite)

        assertEquals(listOf("field", "score", "score"), rows.map { it.kind })
        assertEquals(0, BigDecimal("8.0").compareTo(rows[1].previous))
        assertNull(rows[2].previous)
        assertEquals("Parasite", rows[0].to)
        assertEquals(BigDecimal("8.1"), catalog.detail(parasite, Lang.EN)!!.imdb!!.rating)
    }

    @Test
    fun `without a TMDB key live lookups are empty and only known titles resolve`() {
        val off = mockk<TmdbClient>()
        every { off.enabled } returns false
        val offSync = CatalogSync(off, TitleStore(dsl), GenreStore(dsl)) { }
        val offline =
            CatalogService(TitleMetaQueries(dsl), Discovery(dsl, off), offSync, ShowQueries(dsl), Clock.systemUTC())
        assertEquals(emptyList(), offline.searchTmdb("haine", Lang.NL, null))
        assertEquals(emptyList(), offline.shelf(Shelf.TRENDING, TitleKind.MOVIE, Lang.NL))
        assertNull(offline.person(1, Lang.NL))
        assertEquals(haine, offline.ensureTitle(TitleKind.MOVIE, 406))
        assertEquals(haine, offline.ensureTitle(TitleKind.MOVIE, null, "tt0113247"))
        assertNull(offline.ensureTitle(TitleKind.MOVIE, 1, "tt-unknown"))
        assertNull(offline.episode(severance, 9, 1))
        val e = assertThrows<ApiException> { offline.ensureTitle(TitleKind.MOVIE, 1) }
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE to CatalogSync.TMDB_OFF, e.errorCode to e.reason)
    }
}
