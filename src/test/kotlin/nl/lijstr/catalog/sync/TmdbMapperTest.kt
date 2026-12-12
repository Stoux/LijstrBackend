package nl.lijstr.catalog.sync

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbCountryReleases
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbRelease
import nl.lijstr.catalog.external.tmdb.TmdbReleaseDates
import nl.lijstr.catalog.external.tmdb.TmdbSeason
import nl.lijstr.catalog.external.tmdb.TmdbShow
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TmdbMapperTest {
    private val mapper = ExternalApiConfiguration.snakeCaseMapper()
    private val today = LocalDate.of(2026, 12, 12)

    @Test
    fun `movie with dutch overview but no dutch title`() {
        val s = TmdbMapper.movie(mapper.readValue(fixture("tmdb/movie-406.json"), TmdbMovie::class.java), today)

        assertEquals(TitleKind.MOVIE, s.kind)
        assertEquals(406, s.tmdbId)
        assertEquals("tt0113247", s.imdbId)
        assertEquals("La Haine", s.originalTitle)
        assertEquals(1995, s.year)
        assertEquals(98, s.runtimeMin)
        assertEquals("16", s.nlCertification)
        assertEquals("/8VWm0tNRtt8VjYI4efiMeodKfW0.png", s.logoPath)
        assertEquals("La Haine", s.texts.getValue(Lang.EN).title)
        assertNull(s.texts.getValue(Lang.NL).title)
        assertTrue(
            s.texts
                .getValue(Lang.NL)
                .overview!!
                .startsWith("Tijdens"),
        )
        assertNull(s.texts.getValue(Lang.NL).tagline)
        assertEquals(listOf(18), s.genres.map { it.id })
        assertEquals(12, s.credits.count { it.role == CreditRole.CAST })
        assertEquals(listOf("Mathieu Kassovitz"), s.credits.filter { it.role == CreditRole.DIRECTOR }.map { it.name })
        assertTrue(s.credits.any { it.role == CreditRole.WRITER })
        assertTrue(s.videos.all { it.kind in setOf("trailer", "teaser") })
        assertEquals(setOf("flatrate", "rent", "buy"), s.providers.map { it.offer }.toSet())
        assertEquals(RefreshTier.MONTHLY, s.refreshTier)
    }

    @Test
    fun `non-latin original with a dutch translation`() {
        val s = TmdbMapper.movie(mapper.readValue(fixture("tmdb/movie-496243.json"), TmdbMovie::class.java), today)
        assertEquals("기생충", s.originalTitle)
        assertEquals("Parasite", s.texts.getValue(Lang.NL).title)
        assertEquals("Parasite", s.texts.getValue(Lang.EN).title)
    }

    @Test
    fun `show for the cheap pass`() {
        val s = TmdbMapper.show(mapper.readValue(fixture("tmdb/tv-95396.json"), TmdbShow::class.java), today)

        assertEquals(TitleKind.SHOW, s.kind)
        assertEquals("returning", s.status)
        assertEquals("16", s.nlCertification)
        assertEquals(371980, s.tvdbId)
        assertEquals(listOf(0, 1, 2, 3), s.seasons.map { it.number })
        assertEquals(listOf("Dan Erickson"), s.credits.filter { it.role == CreditRole.CREATOR }.map { it.name })
        assertEquals("Werk is meer dan alleen leven.", s.texts.getValue(Lang.NL).tagline)
        assertNull(s.texts.getValue(Lang.NL).title)
        assertEquals(LocalDate.of(2022, 2, 17), s.releaseDate)
    }

    @Test
    fun `episodes from season appends`() {
        val node = mapper.readTree(fixture("tmdb/tv-95396-seasons.json"))
        val seasons =
            listOf("season/1", "season/2").map { mapper.treeToValue(node.get(it) as JsonNode, TmdbSeason::class.java) }
        val episodes = TmdbMapper.episodes(seasons)
        assertEquals(19, episodes.size)
        val pilot = episodes[0]
        assertEquals(listOf(1, 1), listOf(pilot.season, pilot.number))
        assertEquals("Good News About Hell", pilot.name)
        assertEquals(LocalDate.of(2022, 2, 17), pilot.airDate)
        assertEquals(59, pilot.runtimeMin)
    }

    @Test
    fun `certification prefers theatrical, then the latest`() {
        val dates =
            TmdbReleaseDates(
                listOf(
                    TmdbCountryReleases(
                        "NL",
                        listOf(
                            TmdbRelease("", "2020-01-01", 3),
                            TmdbRelease("6", "2021-01-01", 5),
                            TmdbRelease("12", "2019-01-01", 3),
                        ),
                    ),
                ),
            )
        assertEquals("12", TmdbMapper.movieCertification(dates))
        assertNull(TmdbMapper.movieCertification(null))
    }

    @Test
    fun `show statuses`() {
        assertEquals("ended", TmdbMapper.showStatus("Ended"))
        assertEquals("canceled", TmdbMapper.showStatus("Canceled"))
        assertEquals("returning", TmdbMapper.showStatus("In Production"))
        assertNull(TmdbMapper.showStatus(""))
    }

    @Test
    fun `refresh tiers`() {
        assertEquals(RefreshTier.WEEKLY, RefreshTier.movie(today.minusMonths(3), today))
        assertEquals(RefreshTier.WEEKLY, RefreshTier.movie(null, today))
        assertEquals(RefreshTier.MONTHLY, RefreshTier.movie(today.minusYears(2), today))
        assertEquals(RefreshTier.DAILY, RefreshTier.show(true, null, today))
        assertEquals(RefreshTier.DAILY, RefreshTier.show(false, today.minusDays(3), today))
        assertEquals(RefreshTier.MONTHLY, RefreshTier.show(false, today.minusYears(1), today))
        assertEquals(RefreshTier.WEEKLY, RefreshTier.of(2))
        assertEquals(RefreshTier.MONTHLY, RefreshTier.of(null))
    }

    @Test
    fun `dates`() {
        assertNull(TmdbMapper.date(""))
        assertEquals(LocalDate.of(1995, 12, 14), TmdbMapper.date("1995-12-14T00:00:00.000Z"))
    }
}
