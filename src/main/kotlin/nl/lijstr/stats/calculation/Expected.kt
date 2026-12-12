package nl.lijstr.stats.calculation

import nl.lijstr.opinions.calculation.Scores

/** Someone you share a group with who scored the title. */
data class OtherScore(
    val score: Double,
    /** Their own average over everything they scored. */
    val theirMean: Double,
    /** Taste match with you, null when unknown (below 20 co-rated). */
    val matchPct: Int?,
)

/** Your own habits, from everything you scored. */
data class Habits(
    val mean: Double,
    /** mean(your score − IMDb) over your scored titles with an IMDb rating; null without any. */
    val imdbOffset: Double?,
)

/**
 * "Verwacht" (calculations.md §4): 70 % taste-weighted group + 30 % IMDb on your scale; IMDb +
 * your offset when nobody in the group scored it; the group part alone without IMDb. 1.0-10.
 */
object Expected {
    const val GROUP_SHARE = 0.7
    const val IMDB_SHARE = 0.3
    const val UNKNOWN_WEIGHT = 0.25
    private const val PERCENT = 100.0

    fun of(
        me: Habits,
        others: List<OtherScore>,
        imdb: Double?,
    ): Double? {
        val group = groupPart(me, others)
        val fromImdb = imdb?.let { it + (me.imdbOffset ?: 0.0) }
        val blended =
            when {
                group != null && fromImdb != null -> GROUP_SHARE * group + IMDB_SHARE * fromImdb
                else -> group ?: fromImdb
            }
        return blended?.let { Scores.round1(Scores.clamp(it)) }
    }

    /** `mean_me + Σ w (r − mean_u) / Σ w`, `w = max(0, match / 100)²`, unknown match weighs 0.25. */
    fun groupPart(
        me: Habits,
        others: List<OtherScore>,
    ): Double? {
        var weighted = 0.0
        var weights = 0.0
        others.forEach {
            val w = weight(it.matchPct)
            weighted += w * (it.score - it.theirMean)
            weights += w
        }
        return if (weights == 0.0) null else me.mean + weighted / weights
    }

    fun weight(matchPct: Int?): Double =
        matchPct?.let {
            val m = maxOf(0.0, it / PERCENT)
            m * m
        } ?: UNKNOWN_WEIGHT
}
