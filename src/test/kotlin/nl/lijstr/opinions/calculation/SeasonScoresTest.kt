package nl.lijstr.opinions.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeasonScoresTest {
    @Test
    fun `explicit wins, then 25 percent of aired numbered, tentative under 40`() {
        assertEquals(SeasonScore(6.0, ScoreKind.EXPLICIT, 2, 10), SeasonScores.season(6.0, listOf(8.0, 9.0), 10))
        assertEquals(SeasonScore(8.0, ScoreKind.TENTATIVE, 3, 10), SeasonScores.season(null, listOf(7.0, 8.0, 9.0), 10))
        assertEquals(ScoreKind.CALCULATED, SeasonScores.season(null, listOf(7.0, 8.0, 9.0, 8.0), 10).kind)
        assertEquals(ScoreKind.NONE, SeasonScores.season(null, listOf(7.0, 8.0), 10).kind)
        // A one-episode season needs that one number.
        assertEquals(ScoreKind.CALCULATED, SeasonScores.season(null, listOf(7.0), 1).kind)
    }

    @Test
    fun `thumbs colour only from three thumbs and never become a number`() {
        assertEquals(
            SeasonScore(7.0, ScoreKind.THUMBS, 0, 10),
            SeasonScores.season(null, emptyList(), 10, up = 2, down = 1),
        )
        assertEquals(ScoreKind.NONE, SeasonScores.season(null, emptyList(), 10, up = 2).kind)
        assertEquals(9.0, SeasonScores.thumbColour(4, 0))
    }

    @Test
    fun `series score from explicit or the seasons that have a real score`() {
        val seasons =
            listOf(
                SeasonScore(8.0, ScoreKind.EXPLICIT, 0, 10),
                SeasonScore(7.0, ScoreKind.TENTATIVE, 3, 10),
                SeasonScore(9.0, ScoreKind.THUMBS, 0, 10),
                SeasonScore(null, ScoreKind.NONE, 0, 10),
            )

        assertEquals(SeasonScore(7.5, ScoreKind.CALCULATED, 0, 0), SeasonScores.series(null, seasons))
        assertEquals(ScoreKind.EXPLICIT, SeasonScores.series(6.5, seasons).kind)
        assertNull(SeasonScores.series(null, emptyList()).value)
    }

    @Test
    fun `split needs the smaller side at a third`() {
        val split = listOf(EpisodeVote(8.0, null), EpisodeVote(null, 1), EpisodeVote(5.0, null))
        val notSplit = split + listOf(EpisodeVote(9.0, null), EpisodeVote(null, 1), EpisodeVote(6.5, -1))

        assertTrue(SeasonScores.split(split))
        assertFalse(SeasonScores.split(notSplit))
        assertFalse(SeasonScores.split(listOf(EpisodeVote(8.0, null))))
    }

    @Test
    fun `tally counts thumbs, averages numbers, fixed reactions only`() {
        val tally =
            SeasonScores.tally(
                listOf(EpisodeVote(8.0, 1), EpisodeVote(null, 1), EpisodeVote(null, -1), EpisodeVote(6.0, null)),
                listOf("😂", "🔥", "😂", "🦄"),
            )

        assertEquals(2, tally.up)
        assertEquals(1, tally.down)
        assertEquals(Average(7.0, 2), tally.average)
        assertEquals(listOf("😂" to 2, "🔥" to 1), tally.top)
    }

    @Test
    fun `IMDb season is vote weighted`() {
        assertEquals(8.5, SeasonScores.imdbSeason(listOf(8.0 to 100, 9.0 to 100)))
        assertEquals(8.8, SeasonScores.imdbSeason(listOf(8.0 to 100, 9.0 to 400)))
        assertNull(SeasonScores.imdbSeason(emptyList()))
    }
}
