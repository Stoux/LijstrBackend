package nl.lijstr.opinions.calculation

import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TasteMatchTest {
    private fun scores(vararg values: Double) = values.withIndex().associate { (i, v) -> i.toLong() to v }

    @Test
    fun `identical taste on another scale is a full match`() {
        val a = scores(*DoubleArray(20) { 5.0 + (it % 5) })
        val b = scores(*DoubleArray(20) { 3.0 + 2 * (it % 5) * 0.8 })

        assertEquals(Match(99, 20), TasteMatch.of(a, b))
    }

    @Test
    fun `below twenty co-rated it is unknown`() {
        val a = scores(*DoubleArray(19) { 5.0 + it % 3 })

        assertEquals(Match(null, 19), TasteMatch.of(a, a))
    }

    @Test
    fun `opposite taste clamps to zero, no variance is unknown`() {
        val a = scores(*DoubleArray(20) { 5.0 + (it % 5) })
        val b = scores(*DoubleArray(20) { 9.0 - (it % 5) })
        val flat = scores(*DoubleArray(20) { 7.0 })

        assertEquals(0, TasteMatch.of(a, b).pct)
        assertNull(TasteMatch.of(a, flat).pct)
    }

    @Test
    fun `a hand-checked pair`() {
        // cov 2.9, var 5.2 and 2.3: r = 2.9 / √(5.2 × 2.3) = 0.839, repeating the pairs changes nothing.
        val xs = listOf(6.0, 7.0, 8.0, 7.0, 9.0)
        val ys = listOf(7.0, 7.0, 8.5, 8.0, 8.5)
        val a = (0 until 20).associate { it.toLong() to xs[it % 5] }
        val b = (0 until 20).associate { it.toLong() to ys[it % 5] }

        assertEquals(84, TasteMatch.of(a, b).pct)
    }
}

class ExpectedTest {
    @Test
    fun `blend of the weighted group and IMDb on your scale`() {
        val me = Habits(mean = 7.0, imdbOffset = -0.5)
        // Both rate 1.0 above their own mean, so the group part is 7.0 + 1.0 = 8.0.
        val others = listOf(OtherScore(8.0, 7.0, 90), OtherScore(7.5, 6.5, null))

        // 0.7 × 8.0 + 0.3 × (7.5 − 0.5) = 7.7
        assertEquals(7.7, Expected.of(me, others, imdb = 7.5))
    }

    @Test
    fun `without group scores it is IMDb plus your offset, without IMDb the group part`() {
        val me = Habits(mean = 6.5, imdbOffset = 0.4)

        assertEquals(7.6, Expected.of(me, emptyList(), imdb = 7.2))
        assertEquals(7.5, Expected.of(me, listOf(OtherScore(9.0, 8.0, 80)), imdb = null))
        assertNull(Expected.of(me, emptyList(), imdb = null))
        assertEquals(7.2, Expected.of(Habits(6.5, null), emptyList(), imdb = 7.2))
    }

    @Test
    fun `weights square the match, negative matches count for nothing`() {
        assertEquals(0.81, Expected.weight(90), 1e-9)
        assertEquals(0.0, Expected.weight(0))
        assertEquals(Expected.UNKNOWN_WEIGHT, Expected.weight(null))
        assertNull(Expected.groupPart(Habits(7.0, null), listOf(OtherScore(9.0, 7.0, 0))))
        assertEquals(10.0, Expected.of(Habits(9.8, 2.0), emptyList(), imdb = 9.5))
    }
}

/**
 * The leave-one-out backtest of calculations.md §4 on a synthetic group (the real data stays out
 * of the repo): people share a sense of quality but differ in scale habits and taste clusters.
 * The method ranking should match the real run.
 */
class BacktestTest {
    @Test
    fun `the blend beats your own average and IMDb alone`() {
        val random = Random(42)
        val titles = 300
        val quality = List(titles) { 4.0 + random.nextDouble() * 5.0 }
        val clusterTwist = List(titles) { random.nextDouble() * 2.0 - 1.0 }
        val imdb =
            (0 until titles).associate {
                it.toLong() to (quality[it] + random.nextDouble() * 1.2 - 0.6).round1()
            }
        val scores =
            (1L..8L).associateWith { user ->
                val bias = random.nextDouble() * 2.0 - 1.0
                val twist = if (user % 2 == 0L) 1.0 else -1.0
                (0 until titles)
                    .filter { random.nextDouble() < 0.7 }
                    .associate {
                        val raw = quality[it] + bias + twist * clusterTwist[it] + random.nextDouble() - 0.5
                        it.toLong() to raw.coerceIn(1.0, 10.0).round1()
                    }
            }

        val results = Backtest.run(scores, imdb)

        val error = results.mapValues { it.value.meanError }
        assertTrue(error.getValue(Method.BLEND) < error.getValue(Method.OWN_AVERAGE), "$error")
        assertTrue(error.getValue(Method.BLEND) < error.getValue(Method.IMDB), "$error")
        assertTrue(error.getValue(Method.WEIGHTED_GROUP) <= error.getValue(Method.GROUP_AVERAGE), "$error")
        assertTrue(error.getValue(Method.IMDB_OFFSET) < error.getValue(Method.OWN_AVERAGE), "$error")
        assertTrue(results.values.all { it.predictions > 0 && it.withinOne in 0.0..1.0 })
    }

    private fun Double.round1() = Math.round(this * 10) / 10.0
}
