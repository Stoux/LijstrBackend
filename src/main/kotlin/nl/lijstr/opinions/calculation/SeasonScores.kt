package nl.lijstr.opinions.calculation

import kotlin.math.ceil

/** How a season or series score came about; the number in the API is the ordinal. */
enum class ScoreKind {
    NONE,
    EXPLICIT,
    CALCULATED,

    /** Calculated from fewer than 40 % of the aired episodes: `~` and dimmed. */
    TENTATIVE,

    /** No score at all, a colour from the thumbs: `3 + 6 × up share`. */
    THUMBS,
}

data class SeasonScore(
    val value: Double?,
    val kind: ScoreKind,
    /** Episodes with a number, for "7.8 · 6/10 met cijfer". */
    val numbered: Int,
    val aired: Int,
)

/** One person's take on one episode: a number and/or a thumb, both optional. */
data class EpisodeVote(
    val score: Double?,
    val thumb: Int?,
)

data class EpisodeTally(
    val up: Int,
    val down: Int,
    val average: Average?,
    val split: Boolean,
    /** The fixed reaction row only, most used first. */
    val top: List<Pair<String, Int>>,
)

/** Season and series scores, thumbs and "verdeeld" (calculations.md §5). */
object SeasonScores {
    const val MIN_COVERAGE = 0.25
    const val TENTATIVE_BELOW = 0.4
    const val MIN_THUMBS = 3
    const val THUMB_BASE = 3.0
    const val THUMB_RANGE = 6.0
    const val FOR_FROM = 7.0
    const val AGAINST_BELOW = 6.0
    private const val SPLIT_SHARE = 3

    /** The reactions that count in tallies; any other emoji is allowed but folds into "+n". */
    val FIXED_REACTIONS = listOf("🔥", "😂", "😭", "🤯", "😱", "😴")

    fun season(
        explicit: Double?,
        episodeScores: List<Double>,
        aired: Int,
        up: Int = 0,
        down: Int = 0,
    ): SeasonScore {
        val numbered = episodeScores.size
        val needed = maxOf(1, ceil(MIN_COVERAGE * aired).toInt())
        return when {
            explicit != null -> {
                SeasonScore(explicit, ScoreKind.EXPLICIT, numbered, aired)
            }

            numbered > 0 && numbered >= needed -> {
                val kind = if (numbered < TENTATIVE_BELOW * aired) ScoreKind.TENTATIVE else ScoreKind.CALCULATED
                SeasonScore(Scores.round1(episodeScores.average()), kind, numbered, aired)
            }

            up + down >= MIN_THUMBS -> {
                SeasonScore(thumbColour(up, down), ScoreKind.THUMBS, numbered, aired)
            }

            else -> {
                SeasonScore(null, ScoreKind.NONE, numbered, aired)
            }
        }
    }

    /** Explicit wins; else the mean of the main seasons that have a real score (thumbs don't count). */
    fun series(
        explicit: Double?,
        seasons: Collection<SeasonScore>,
    ): SeasonScore {
        if (explicit != null) return SeasonScore(explicit, ScoreKind.EXPLICIT, 0, 0)
        val scored = seasons.filter { it.kind != ScoreKind.NONE && it.kind != ScoreKind.THUMBS }.mapNotNull { it.value }
        return if (scored.isEmpty()) {
            SeasonScore(null, ScoreKind.NONE, 0, 0)
        } else {
            SeasonScore(Scores.round1(scored.average()), ScoreKind.CALCULATED, 0, 0)
        }
    }

    fun thumbColour(
        up: Int,
        down: Int,
    ): Double = Scores.round1(THUMB_BASE + THUMB_RANGE * up / (up + down))

    /** Split when the smaller side is at least a third: for = ≥ 7 or 👍, against = < 6 or 👎. */
    fun split(votes: Collection<EpisodeVote>): Boolean {
        val sides = votes.mapNotNull(::side)
        val pro = sides.count { it }
        val contra = sides.size - pro
        return minOf(pro, contra) > 0 && SPLIT_SHARE * minOf(pro, contra) >= sides.size
    }

    fun tally(
        votes: Collection<EpisodeVote>,
        reactions: Collection<String>,
    ): EpisodeTally {
        val counts = reactions.filter { it in FIXED_REACTIONS }.groupingBy { it }.eachCount()
        return EpisodeTally(
            up = votes.count { it.thumb == 1 },
            down = votes.count { it.thumb == -1 },
            average = Scores.average(votes.mapNotNull { it.score }),
            split = split(votes),
            top =
                counts.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, Int>> {
                            it.value
                        }.thenBy { FIXED_REACTIONS.indexOf(it.key) },
                    ).map {
                        it.key to
                            it.value
                    },
        )
    }

    /** IMDb for a season: the mean of its episodes weighted by their votes. */
    fun imdbSeason(episodes: Collection<Pair<Double, Int>>): Double? {
        val votes = episodes.sumOf { it.second.toLong() }
        return if (votes == 0L) null else Scores.round1(episodes.sumOf { it.first * it.second } / votes)
    }

    // A number decides; else the thumb. 6.0-6.9 counts for neither side.
    private fun side(vote: EpisodeVote): Boolean? {
        val score = vote.score
        return when {
            score != null && score >= FOR_FROM -> true
            score != null && score < AGAINST_BELOW -> false
            score != null -> null
            vote.thumb == 1 -> true
            vote.thumb == -1 -> false
            else -> null
        }
    }
}
