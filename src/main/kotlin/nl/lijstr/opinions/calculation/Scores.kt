package nl.lijstr.opinions.calculation

import java.math.BigDecimal
import java.math.RoundingMode

/** An average with the number of scores behind it, shown as `⌀ 7.3 (2)` (calculations.md §1-2). */
data class Average(
    val value: Double,
    val n: Int,
)

object Scores {
    const val MIN = 1.0
    const val MAX = 10.0

    /** One decimal, half up, as every score is shown. */
    fun round1(value: Double): Double = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).toDouble()

    fun clamp(value: Double): Double = value.coerceIn(MIN, MAX)

    /** Mean of the given scores, null without any. */
    fun average(scores: Collection<Double>): Average? =
        if (scores.isEmpty()) null else Average(round1(scores.average()), scores.size)

    /** A score as users may enter it: 1.0-10.0 in steps of 0.1. */
    fun isValid(score: Double): Boolean = score in MIN..MAX && round1(score) == score

    /**
     * Hue for a score on the OKLCH scale (lightness 0.68, chroma 0.16), interpolated between the
     * stops of calculations.md §1. The frontend mirrors this for display.
     */
    fun hue(score: Double): Double {
        val v = score.coerceIn(0.0, MAX)
        val (from, to) = HUE_STOPS.zipWithNext().first { (_, b) -> v <= b.first }
        val t = (v - from.first) / (to.first - from.first)
        return from.second + t * (to.second - from.second)
    }

    /** `theirs − mine`; null when either is missing, 0 counts as equal below 0.05. */
    fun delta(
        theirs: Double?,
        mine: Double?,
    ): Double? = if (theirs == null || mine == null) null else round1(theirs - mine)

    private val HUE_STOPS =
        listOf(
            0.0 to 18.0,
            4.0 to 22.0,
            6.0 to 62.0,
            7.3 to 110.0,
            8.5 to 150.0,
            10.0 to 178.0,
        )
}
