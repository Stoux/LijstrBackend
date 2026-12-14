package nl.lijstr.opinions.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScoresTest {
    @Test
    fun `averages carry their n and one decimal`() {
        assertEquals(Average(7.3, 3), Scores.average(listOf(7.0, 7.5, 7.5)))
        assertEquals(Average(8.1, 2), Scores.average(listOf(8.05, 8.1)))
        assertNull(Scores.average(emptyList()))
    }

    @Test
    fun `valid scores are 1 to 10 in tenths`() {
        assertTrue(Scores.isValid(1.0))
        assertTrue(Scores.isValid(7.4))
        assertTrue(Scores.isValid(10.0))
        assertFalse(Scores.isValid(0.9))
        assertFalse(Scores.isValid(10.1))
        assertFalse(Scores.isValid(7.45))
    }

    @Test
    fun `hue follows the stops`() {
        assertEquals(18.0, Scores.hue(0.0))
        assertEquals(22.0, Scores.hue(4.0))
        assertEquals(42.0, Scores.hue(5.0), 1e-9)
        assertEquals(110.0, Scores.hue(7.3), 1e-9)
        assertEquals(178.0, Scores.hue(10.0))
        assertEquals(178.0, Scores.hue(12.0))
    }

    @Test
    fun `delta is theirs minus mine`() {
        assertEquals(1.2, Scores.delta(8.4, 7.2))
        assertEquals(-0.8, Scores.delta(6.0, 6.8))
        assertNull(Scores.delta(null, 7.0))
        assertEquals(10.0, Scores.clamp(11.3))
        assertEquals(1.0, Scores.clamp(0.2))
    }
}

class VerdictTest {
    @Test
    fun `nobody scored it`() {
        assertEquals(VerdictKind.NONE, Verdicts.of(emptyMap()).kind)
    }

    @Test
    fun `a wide spread is split, naming fans and who didn't like it`() {
        val verdict = Verdicts.of(mapOf(1L to 9.0, 2L to 8.5, 3L to 5.0, 4L to 7.0), mine = 8.0)

        assertEquals(VerdictKind.SPLIT, verdict.kind)
        assertEquals(listOf(1L, 2L), verdict.fans)
        assertEquals(listOf(3L), verdict.dislikers)
        assertEquals(0.6, verdict.youVsThem)
    }

    @Test
    fun `bands by mean`() {
        assertEquals(VerdictKind.LOVED, Verdicts.of(mapOf(1L to 8.0, 2L to 8.6)).kind)
        assertEquals(VerdictKind.SOLID, Verdicts.of(mapOf(1L to 6.5, 2L to 7.0)).kind)
        assertEquals(VerdictKind.SOLID, Verdicts.of(mapOf(1L to 5.8, 2L to 6.2)).kind)
        assertEquals(VerdictKind.AVOID, Verdicts.of(mapOf(1L to 5.5, 2L to 6.0)).kind)
    }

    @Test
    fun `a spread of 3 is split, just under it isn't`() {
        assertEquals(VerdictKind.SPLIT, Verdicts.of(mapOf(1L to 5.0, 2L to 8.0)).kind)
        assertEquals(VerdictKind.SOLID, Verdicts.of(mapOf(1L to 5.1, 2L to 8.0)).kind)
    }
}

class OutstandingTest {
    private fun title(
        id: Long,
        mine: Answer = Answer.NONE,
        seenBy: Int = 0,
        wantToSee: Boolean = false,
        hasScore: Boolean = false,
        noScoreOk: Boolean = false,
        avg: Double? = null,
        suggested: Boolean = false,
    ) = OpenTitle(id, mine, wantToSee, hasScore, noScoreOk, seenBy, avg, suggested)

    @Test
    fun `the four tabs`() {
        val titles =
            listOf(
                title(1, seenBy = 3, avg = 7.0),
                title(2, seenBy = 3, avg = 8.0),
                title(3, seenBy = 0),
                title(4, wantToSee = true),
                title(5, suggested = true, mine = Answer.UNSURE),
                title(6, mine = Answer.YES, seenBy = 2),
                title(7, mine = Answer.YES, noScoreOk = true),
                title(8, mine = Answer.YES, hasScore = true),
                title(9, mine = Answer.NO),
            )

        val buckets = Outstanding.buckets(titles)

        assertEquals(listOf(2L, 1L), buckets.todo.map { it.titleId })
        assertEquals(listOf(4L, 5L), buckets.forYou.map { it.titleId })
        assertEquals(listOf(6L), buckets.noScore.map { it.titleId })
        assertEquals(listOf(5L, 9L), buckets.notSeen.map { it.titleId })
    }

    @Test
    fun `filled is the answered share, rounded down`() {
        val filled = Outstanding.filled(List(10) { title(it.toLong(), if (it < 7) Answer.YES else Answer.NONE) })

        assertEquals(Filled(70, 3, 10), filled)
        assertTrue(filled.low)
        assertFalse(filled.behind)
        assertFalse(filled.showBehind)
        assertEquals(100, Outstanding.filled(emptyList()).pct)
        assertTrue(Filled(50, 25, 50).showBehind)
        assertTrue(Filled(95, 5, 100).behind)
        assertEquals(Answer.UNSURE, Answer.of("unsure"))
        assertEquals(Answer.NONE, Answer.of(null))
    }
}
