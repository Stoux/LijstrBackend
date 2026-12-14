package nl.lijstr.opinions.calculation

enum class VerdictKind {
    /** Nobody of your reviewers scored it. */
    NONE,

    /** Spread (max − min) ≥ 3: "Verdeeld". */
    SPLIT,

    /** Mean ≥ 8: "Unaniem goed". */
    LOVED,

    /** Mean ≥ 6: "Degelijk". */
    SOLID,

    /** Below that: "Afrader". */
    AVOID,
}

data class Verdict(
    val kind: VerdictKind,
    val average: Average?,
    /** Reviewers with a score ≥ 8, highest first; a split verdict names up to two of them. */
    val fans: List<Long>,
    /** Reviewers with a score below 6, lowest first. */
    val dislikers: List<Long>,
    /** Your score minus the reviewers' mean, when you scored it. */
    val youVsThem: Double?,
)

/**
 * The verdict line over your reviewers' latest scores (calculations.md §9, films). Tuned on the
 * real scores (median 6.9): 3 / 8 / 6 gives ~5 % Verdeeld, ~7 % Unaniem goed, ~22 % Afrader.
 */
object Verdicts {
    const val SPLIT_SPREAD = 3.0
    const val FAN = 8.0
    const val DISLIKE = 6.0
    const val LOVED = 8.0
    const val SOLID = 6.0

    fun of(
        scores: Map<Long, Double>,
        mine: Double? = null,
    ): Verdict {
        val average =
            Scores.average(scores.values) ?: return Verdict(VerdictKind.NONE, null, emptyList(), emptyList(), null)
        val spread = scores.values.max() - scores.values.min()
        val kind =
            when {
                spread >= SPLIT_SPREAD -> VerdictKind.SPLIT
                average.value >= LOVED -> VerdictKind.LOVED
                average.value >= SOLID -> VerdictKind.SOLID
                else -> VerdictKind.AVOID
            }
        val fans =
            scores
                .filterValues { it >= FAN }
                .entries
                .sortedByDescending { it.value }
                .map { it.key }
        val dislikers =
            scores
                .filterValues { it < DISLIKE }
                .entries
                .sortedBy { it.value }
                .map { it.key }
        return Verdict(kind, average, fans, dislikers, mine?.let { Scores.round1(it - scores.values.average()) })
    }
}
