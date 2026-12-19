package nl.lijstr.stats.calculation

import nl.lijstr.stats.calculation.StatsFixtures.d
import nl.lijstr.stats.calculation.StatsFixtures.episode
import nl.lijstr.stats.calculation.StatsFixtures.film
import nl.lijstr.stats.calculation.StatsFixtures.score
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YearReviewCalcTest {
    private val facts =
        PersonFacts(
            watches =
                listOf(
                    film(1, "2026-03-01", minutes = 100),
                    film(2, "2026-03-02", minutes = 120),
                    film(3, "2026-10-05", minutes = 90),
                    film(4, "2026-10-06", minutes = 90),
                    episode(10, 101, "2026-03-03"),
                    episode(10, 102, "2026-03-03"),
                    episode(11, 111, "2026-05-01"),
                    film(5, null),
                ),
            scores =
                listOf(
                    score(1, 9.0, "2026-03-01", review = true),
                    score(2, 9.0, "2026-03-05"),
                    score(3, 4.5, "2026-10-05"),
                    score(4, 7.0, "2026-10-06"),
                    score(10, 8.0, "2026-04-01", show = true),
                    score(5, 6.0, "2019-06-01"),
                    score(6, 8.8, "2019-07-01", review = true),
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
                        progress = "✓",
                        seasons = 1,
                        episodes = 2,
                    ),
                    ShowOutcome(
                        1,
                        11,
                        finished = false,
                        stopped = true,
                        firstAt = d("2026-05-01"),
                        lastAt = d("2026-05-01"),
                    ),
                ),
            titles =
                mapOf(
                    1L to TitleFacts(listOf(18), 7.5, 1995),
                    2L to TitleFacts(listOf(18), 8.0, 2019),
                    3L to TitleFacts(listOf(35), 6.9, 1960),
                    4L to TitleFacts(listOf(18), null, 2001),
                    5L to TitleFacts(listOf(27), 6.0, 1990),
                    6L to TitleFacts(listOf(35, 18), 7.0, 1950),
                ),
            genreNames = mapOf(18 to "Drama", 35 to "Komedie", 27 to "Horror"),
            matches = mapOf(2L to (91 to 120), 3L to (70 to 60), 4L to (99 to 20), 5L to (null to 10)),
        )

    private val others =
        Others(
            mapOf(
                2L to listOf(UserScore(2, 8.5), UserScore(3, 9.1)),
                3L to listOf(UserScore(2, 8.0), UserScore(3, 8.5), UserScore(4, 9.0)),
                4L to listOf(UserScore(2, 7.0), UserScore(3, 7.5), UserScore(4, 7.0)),
            ),
        )

    @Test
    fun `a dated year gets every card`() {
        val me = YearReviewCalc.me(2026, facts, others)
        assertEquals(YirTotals(minutes = 535, films = 4, episodes = 3, scores = 5, reviews = 1), me.totals)
        // 9.0 twice: the most recent wins.
        assertEquals(YirNumber1(2, 9.0, UserScore(3, 9.1)), me.number1)
        assertEquals(YirLetdown(3, 4.5, 6.9), me.letdown)
        assertEquals(YirShowOfYear(10, 2, "✓", 8.0, 1, 2), me.showOfYear)
        assertEquals(
            YirSeries(
                finished = 1,
                started = 2,
                stopped = 1,
                episodes = 3,
                finishedShows = listOf(10),
                stoppedShows = listOf(11),
            ),
            me.seriesNumbers,
        )
        assertEquals(YirTwin(Compare(2, 91, 120), Compare(3, 70, 60)), me.twin)
        assertEquals(YirClash(3, 4.5, 8.5, 3), me.clash)
        val records = me.records!!
        assertEquals(10, records.busiestMonth)
        assertEquals(2, records.busiestFilms)
        assertEquals(Streak(3, d("2026-03-01"), d("2026-03-03")), records.streak)
        val taste = me.taste!!
        assertEquals(listOf(GenrePct(18, "Drama", 75), GenrePct(35, "Komedie", 25)), taste.genres)
        assertEquals(TitleYear(3, 1960), taste.oldest)
    }

    @Test
    fun `an old-Lijstr year comes from scores only`() {
        val me = YearReviewCalc.me(2019, facts, others)
        assertTrue(YearReviewCalc.oldLijstr(2019, facts.watches))
        assertEquals(YirTotals(minutes = null, films = 2, episodes = 0, scores = 2, reviews = 1), me.totals)
        assertEquals(YirNumber1(6, 8.8, null), me.number1)
        assertEquals(YirLetdown(5, 6.0, 6.0), me.letdown)
        assertNull(me.showOfYear)
        assertNull(me.seriesNumbers)
        assertNull(me.records)
        assertNull(me.clash)
        assertEquals(TitleYear(6, 1950), me.taste!!.oldest)
    }

    @Test
    fun `an empty year has no cards but the twin`() {
        val me = YearReviewCalc.me(2010, facts, others)
        assertNull(me.totals)
        assertNull(me.number1)
        assertNull(me.taste)
        assertEquals(2L, me.twin!!.best.userId)
        assertNull(YearReviewCalc.twin(mapOf(2L to (90 to 49))))
        assertNull(YearReviewCalc.twin(mapOf(2L to (90 to 60))).let { it!!.worst })
    }

    @Test
    fun `group cards`() {
        val group =
            GroupFacts(
                memberIds = listOf(1, 2, 3),
                scores =
                    listOf(
                        score(1, 8.0, "2026-02-01", user = 1),
                        score(1, 9.0, "2026-02-01", user = 2),
                        score(1, 8.5, "2026-02-01", user = 3),
                        score(2, 3.0, "2026-02-01", user = 1),
                        score(2, 9.5, "2026-02-01", user = 2),
                        score(2, 6.0, "2026-02-01", user = 3),
                        score(3, 2.0, "2026-02-01", user = 1),
                        score(3, 9.4, "2026-02-01", user = 2),
                        score(7, 9.9, "2019-01-01", user = 1),
                    ),
                watches =
                    listOf(
                        film(1, "2026-02-01", user = 1),
                        film(1, "2026-02-01", user = 2),
                        film(2, "2026-02-02", user = 3),
                        episode(5, 1, "2026-03-01", user = 2),
                        film(99, "2026-03-01", user = 2),
                    ),
                listed = setOf(1, 2, 3, 5, 7),
                imdb = emptyMap(),
                match = { _, _ -> null },
            )
        val g = GroupYearCalc.group(2026, group, mapOf(1L to 2, 4L to 9))
        assertEquals(YirGroupTotals(minutes = 345, titles = 3, watches = 4, memberIds = listOf(1, 2, 3)), g.totals)
        assertEquals(YirGroupFavourite(1, 8.5, 3), g.favourite)
        assertEquals(YirGroupDivisive(2, UserScore(1, 3.0), UserScore(2, 9.5)), g.divisive)
        val awards = g.awards!!
        // three scores each: too few to call anyone strict or kind
        assertNull(awards.strictest)
        assertNull(awards.kindest)
        assertEquals(1L, awards.mostFilms!!.userId)
        assertEquals(UserValue(2, 1.0), awards.binger)
        assertEquals(UserValue(1, 2.0), awards.mostReviews)

        val old = GroupYearCalc.group(2019, group, emptyMap())
        assertEquals(YirGroupTotals(minutes = null, titles = 1, watches = 1, memberIds = listOf(1, 2, 3)), old.totals)
        assertNull(old.favourite)
        assertEquals(1L, old.awards!!.mostFilms!!.userId)
        val none = GroupYearCalc.group(2010, group, emptyMap())
        assertNull(none.totals)
        assertNull(none.awards)
    }

    @Test
    fun `strictest and kindest need 10 scores in the year, and two people`() {
        val titles = (1L..10L).toList()

        fun scores(
            user: Long,
            value: Double,
            n: Int,
        ) = titles.take(n).map { score(it, value, "2026-02-01", user = user) }

        fun facts(scores: List<ScoreFact>) =
            GroupFacts(
                memberIds = listOf(1, 2, 3),
                scores = scores,
                watches = emptyList(),
                listed = titles.toSet(),
                imdb = emptyMap(),
                match = { _, _ -> null },
            )

        val three =
            GroupYearCalc.group(
                2026,
                facts(scores(1, 5.0, 10) + scores(2, 8.0, 10) + scores(3, 2.0, 9)),
                emptyMap(),
            )
        val awards = three.awards!!
        assertEquals(UserValue(1, 5.0), awards.strictest)
        assertEquals(UserValue(2, 8.0), awards.kindest)

        val alone = GroupYearCalc.group(2026, facts(scores(1, 5.0, 10) + scores(2, 8.0, 9)), emptyMap())
        assertNull(alone.awards?.strictest)
        assertNull(alone.awards?.kindest)
    }
}
