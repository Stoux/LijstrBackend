package nl.lijstr.stats.calculation

import nl.lijstr.stats.calculation.StatsFixtures.TODAY
import nl.lijstr.stats.calculation.StatsFixtures.d
import nl.lijstr.stats.calculation.StatsFixtures.episode
import nl.lijstr.stats.calculation.StatsFixtures.film
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordsTest {
    @Test
    fun `periods cut by date and undated only counts under all`() {
        assertEquals(d("2025-12-12"), Period.TWELVE_MONTHS.from(TODAY))
        assertEquals(d("2026-01-01"), Period.YEAR.from(TODAY))
        assertNull(Period.ALL.from(TODAY))
        assertTrue(Period.TWELVE_MONTHS.contains(d("2025-12-12"), TODAY))
        assertFalse(Period.TWELVE_MONTHS.contains(d("2025-12-11"), TODAY))
        assertFalse(Period.YEAR.contains(d("2025-12-31"), TODAY))
        assertFalse(Period.YEAR.contains(null, TODAY))
        assertTrue(Period.ALL.contains(null, TODAY))
        assertFalse(Period.ALL.contains(d("2026-12-13"), TODAY))
        assertEquals(Period.YEAR, Period.of("year"))
        assertEquals(Period.TWELVE_MONTHS, Period.of("nonsense"))
    }

    @Test
    fun `type toggle`() {
        assertTrue(StatsType.ALL.includes(true) && StatsType.ALL.includes(false))
        assertTrue(StatsType.SHOW.includes(true))
        assertFalse(StatsType.SHOW.includes(false))
        assertTrue(StatsType.MOVIE.includes(false))
        assertEquals(StatsType.MOVIE, StatsType.of("movie"))
        assertEquals(StatsType.ALL, StatsType.of("x"))
    }

    @Test
    fun `minutes use the runtime, a fallback, and half for a partial watch`() {
        assertEquals(120, Minutes.of(120, false, false))
        assertEquals(115, Minutes.of(null, false, false))
        assertEquals(45, Minutes.of(0, true, false))
        assertEquals(23, Minutes.of(45, true, true))
        assertEquals(null, emptyList<Double>().mean1())
        assertEquals(7.3, listOf(7.0, 7.5, 7.5).mean1())
    }

    @Test
    fun `the longest streak wins, the latest on a tie`() {
        val days =
            listOf(
                "2026-03-01",
                "2026-03-02",
                "2026-03-03",
                "2026-03-10",
                "2026-05-01",
                "2026-05-02",
                "2026-05-03",
                "2026-03-02",
            )
        assertEquals(Streak(3, d("2026-05-01"), d("2026-05-03")), Records.streak(days.map(::d)))
        assertEquals(Streak(1, d("2026-01-01"), d("2026-01-01")), Records.streak(listOf(d("2026-01-01"))))
        assertNull(Records.streak(emptyList()))
    }

    @Test
    fun `a binge is most episodes of one show on one day`() {
        val ws =
            listOf(
                episode(5, 1, "2026-05-03"),
                episode(5, 2, "2026-05-03"),
                episode(5, 3, "2026-05-03"),
                episode(6, 1, "2026-05-04"),
                episode(6, 2, "2026-05-04"),
                episode(6, 3, "2026-05-04"),
                episode(7, 1, null),
                film(1, "2026-05-03"),
            )
        assertEquals(Binge(6, 3, d("2026-05-04")), Records.binge(ws))
        assertNull(Records.binge(listOf(film(1, "2026-01-01"))))
    }

    @Test
    fun `buckets per month or per year, dated watches only`() {
        val ws =
            listOf(
                film(1, "2026-12-01", minutes = 90),
                episode(5, 1, "2026-12-02"),
                film(2, "2025-12-20"),
                film(3, null),
                film(4, "2023-04-01"),
            )
        val year = Records.buckets(Period.YEAR, TODAY, ws)
        assertEquals(12, year.size)
        assertEquals(Bucket("2026-12", 1, 90, 1, 45), year.last())
        val months = Records.buckets(Period.TWELVE_MONTHS, TODAY, ws)
        assertEquals(listOf("2026-01", "2026-12"), listOf(months.first().key, months.last().key))
        assertEquals(0, months.first().films)
        val all = Records.buckets(Period.ALL, TODAY, ws)
        assertEquals(listOf("2023", "2024", "2025", "2026"), all.map { it.key })
        assertEquals(listOf(1, 0, 1, 1), all.map { it.films })
        assertEquals(listOf("2026"), Records.bucketKeys(Period.ALL, TODAY, null))
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1), Records.perMonth(2026, ws.filter { !it.show }))
    }
}
