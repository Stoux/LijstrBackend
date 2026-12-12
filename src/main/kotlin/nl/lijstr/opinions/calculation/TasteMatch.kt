package nl.lijstr.opinions.calculation

import kotlin.math.roundToInt
import kotlin.math.sqrt

data class Match(
    /** 0-99, null below [TasteMatch.MIN_CO_RATED] co-rated titles ("Te weinig overlap"). */
    val pct: Int?,
    /** Titles both people scored. */
    val n: Int,
)

/**
 * Taste match = Pearson correlation × 100 over titles both people scored, clamped 0-99
 * (calculations.md §3). Correlation ignores scale habits (5-9 vs 3-10).
 */
object TasteMatch {
    const val MIN_CO_RATED = 20
    private const val MAX_PCT = 99
    private const val PERCENT = 100.0

    fun of(
        a: Map<Long, Double>,
        b: Map<Long, Double>,
    ): Match {
        val shared = a.keys.intersect(b.keys)
        if (shared.size < MIN_CO_RATED) return Match(null, shared.size)
        val r = pearson(shared.map { a.getValue(it) }, shared.map { b.getValue(it) })
        return Match(r?.let { (PERCENT * it).roundToInt().coerceIn(0, MAX_PCT) }, shared.size)
    }

    /** Null when either side has no variance (everything the same score). */
    fun pearson(
        xs: List<Double>,
        ys: List<Double>,
    ): Double? {
        val mx = xs.average()
        val my = ys.average()
        var cov = 0.0
        var vx = 0.0
        var vy = 0.0
        xs.indices.forEach { i ->
            val dx = xs[i] - mx
            val dy = ys[i] - my
            cov += dx * dy
            vx += dx * dx
            vy += dy * dy
        }
        return if (vx == 0.0 || vy == 0.0) null else cov / sqrt(vx * vy)
    }
}
