package nl.lijstr.stats.calculation

import nl.lijstr.stats.calculation.StatsFixtures.TODAY
import nl.lijstr.stats.calculation.StatsFixtures.d
import nl.lijstr.stats.calculation.StatsFixtures.episode
import nl.lijstr.stats.calculation.StatsFixtures.film
import nl.lijstr.stats.calculation.StatsFixtures.score
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PersonalStatsCalcTest {
    private val facts =
        PersonFacts(
            watches =
                listOf(
                    // An old-Lijstr film, undated, watched again this year.
                    film(1, null),
                    film(1, "2026-03-01", where = "netflix"),
                    film(2, "2026-03-02", minutes = 120, where = "server", connection = 9),
                    film(3, "2024-06-01", where = "cinema"),
                    episode(10, 101, "2026-03-03"),
                    episode(10, 102, "2026-03-03"),
                ),
            scores =
                listOf(
                    score(1, 8.0, "2017-05-01"),
                    score(2, 6.4, "2026-03-02"),
                    score(4, 9.6, "2026-04-01"),
                    score(10, 7.0, "2026-03-03", show = true),
                ),
            shows =
                listOf(
                    ShowOutcome(
                        1,
                        10,
                        finished = true,
                        stopped = false,
                        firstAt = d("2026-03-03"),
                        lastAt = d("2026-03-03"),
                    ),
                    ShowOutcome(
                        1,
                        11,
                        finished = false,
                        stopped = true,
                        firstAt = d("2020-01-01"),
                        lastAt = d("2020-02-01"),
                    ),
                ),
            titles =
                mapOf(
                    1L to TitleFacts(listOf(18, 35), 7.0, 1995),
                    2L to TitleFacts(listOf(18), 7.9, 2019),
                    4L to TitleFacts(listOf(27), null, 1980),
                    10L to TitleFacts(listOf(18), 8.7, 2022),
                ),
            genreNames = mapOf(18 to "Drama", 35 to "Komedie"),
            matches = mapOf(2L to (80 to 120), 3L to (null to 5), 4L to (60 to 300)),
        )

    @Test
    fun `this year, everything`() {
        val s = PersonalStatsCalc.compute(facts, Period.YEAR, StatsType.ALL, TODAY)
        assertEquals(d("2026-01-01"), s.from)
        assertEquals(
            Kpis(
                minutes = 310,
                films = 2,
                filmsScored = 2,
                rewatches = 1,
                shows = 1,
                showsFinished = 1,
                episodes = 2,
                avg = 7.7,
                scored = 3,
            ),
            s.kpis,
        )
        assertEquals(12, s.buckets.size)
        assertEquals(Bucket("2026-03", 2, 220, 2, 90), s.buckets[2])
        assertEquals(Scoring(7.7, 3, listOf(0, 0, 0, 0, 0, 0, 1, 1, 0, 1)), s.scoring)
        assertEquals(listOf(GenreStat(18, "Drama", 2, 6.7), GenreStat(27, "27", 1, 9.6)), s.genres)
        assertEquals(Streak(3, d("2026-03-01"), d("2026-03-03")), s.records.streak)
        assertEquals(Binge(10, 2, d("2026-03-03")), s.records.binge)
        assertEquals(Counted(1, 2), s.records.rewatched)
        assertEquals(ScoredTitle(2, 6.4), s.records.strictest)
        assertEquals(1 to 0, s.records.finished to s.records.stopped)
        assertEquals(
            listOf("netflix" to null, "server" to 9L),
            s.where
                .map {
                    it.kind to it.connectionId
                }.sortedBy { it.first },
        )
        assertEquals(listOf(50, 50), s.where.map { it.pct })
        assertEquals(
            listOf(ImdbDiff(2, 6.4, 7.9, -1.5), ImdbDiff(10, 7.0, 8.7, -1.7)).sortedByDescending {
                kotlin.math.abs(it.diff)
            },
            s.vsImdb,
        )
        assertEquals(listOf(2L, 4L, 3L), s.compare.map { it.userId })
    }

    @Test
    fun `films only, all time, undated films count as seen but not in minutes`() {
        val s = PersonalStatsCalc.compute(facts, Period.ALL, StatsType.MOVIE, TODAY)
        assertEquals(3, s.kpis.films)
        assertEquals(320, s.kpis.minutes)
        assertEquals(listOf("2024", "2025", "2026"), s.buckets.map { it.key })
        assertNull(s.records.binge)
        assertEquals(0 to 0, s.records.finished to s.records.stopped)
        assertEquals(1, s.where.count { it.kind == "cinema" })
    }

    @Test
    fun `series only over the last 12 months`() {
        val s = PersonalStatsCalc.compute(facts, Period.TWELVE_MONTHS, StatsType.SHOW, TODAY)
        assertEquals(0, s.kpis.films)
        assertEquals(2, s.kpis.episodes)
        assertNull(s.records.rewatched)
        assertEquals(7.0, s.kpis.avg)
        val empty =
            PersonalStatsCalc.compute(
                facts.copy(watches = emptyList(), scores = emptyList()),
                Period.YEAR,
                StatsType.ALL,
                TODAY,
            )
        assertEquals(emptyList(), empty.where)
        assertNull(empty.scoring.avg)
        assertNull(empty.records.streak)
    }
}
