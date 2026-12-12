package nl.lijstr.stats.calculation

import nl.lijstr.stats.calculation.StatsFixtures.TODAY
import nl.lijstr.stats.calculation.StatsFixtures.d
import nl.lijstr.stats.calculation.StatsFixtures.episode
import nl.lijstr.watching.calculation.EpisodeRef
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShowSummariesTest {
    // Two seasons of four aired episodes, a special, and one episode still to come.
    private val episodes =
        (1..2).flatMap { s -> (1..4).map { e -> EpisodeRef(s * 10L + e, s, e, d("2025-0$s-0$e")) } } +
            EpisodeRef(1, 0, 1, d("2025-01-01")) +
            EpisodeRef(31, 3, 1, d("2027-01-01"))

    private fun input(
        ratings: List<ShowRating> = emptyList(),
        marks: List<EpisodeMark> = emptyList(),
        states: List<SeasonStateRow> = emptyList(),
        state: ShowState? = null,
        watches: List<WatchFact> = emptyList(),
        running: Boolean = true,
    ) = ShowInput(1, 7, episodes, running, ratings, marks, states, state, watches)

    private fun mark(
        episode: Long,
        score: Double?,
        date: String = "2026-02-01",
    ) = EpisodeMark(1, 7, episode, score, null, d(date))

    @Test
    fun `an explicit series score wins and carries its review`() {
        val s = ShowSummaries.score(input(ratings = listOf(ShowRating(1, 7, null, 8.4, true, d("2026-05-01")))), TODAY)
        assertEquals(ScoreFact(1, 7, true, 8.4, d("2026-05-01"), true), s)
    }

    @Test
    fun `otherwise the mean of season scores from episode numbers and season ratings`() {
        val marks = listOf(mark(11, 8.0), mark(12, 6.0, "2026-03-01"))
        val ratings = listOf(ShowRating(1, 7, 2, 9.0, false, d("2026-01-15")))
        assertEquals(
            ScoreFact(1, 7, true, 8.0, d("2026-03-01"), false),
            ShowSummaries.score(input(ratings, marks), TODAY),
        )
        // Only thumbs, or nothing: no series score.
        assertNull(ShowSummaries.score(input(marks = listOf(EpisodeMark(1, 7, 11, null, 1, d("2026-01-01")))), TODAY))
        assertNull(ShowSummaries.score(input(), TODAY))
    }

    @Test
    fun `outcome follows the watching maths`() {
        val all = (1..2).flatMap { s -> (1..4).map { e -> episode(7, s * 10L + e, "2026-0$s-1$e") } }
        // Caught up on a running show is still watching; on an ended one it's finished.
        assertTrue(!ShowSummaries.outcome(input(watches = all), TODAY)!!.finished)
        val finished = ShowSummaries.outcome(input(watches = all, running = false), TODAY)!!
        assertTrue(finished.finished)
        assertEquals(d("2026-01-11") to d("2026-02-14"), finished.firstAt to finished.lastAt)
        assertEquals(2 to 8, finished.seasons to finished.episodes)

        val stopped =
            ShowSummaries.outcome(
                input(state = ShowState(1, 7, "stopped", null, d("2026-06-01")), watches = all.take(2)),
                TODAY,
            )!!
        assertTrue(stopped.stopped)
        assertEquals(d("2026-06-01"), stopped.lastAt)

        val bulk =
            ShowSummaries.outcome(
                input(states = listOf(SeasonStateRow(1, 7, 1, "all", null, d("2026-04-01")))),
                TODAY,
            )!!
        assertNull(bulk.firstAt)
        assertEquals(d("2026-04-01"), bulk.lastAt)
        assertNull(ShowSummaries.outcome(input(), TODAY))
    }
}
