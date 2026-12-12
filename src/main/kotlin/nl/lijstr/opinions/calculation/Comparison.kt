package nl.lijstr.opinions.calculation

/** One title both of you scored. */
data class Duo(
    val titleId: Long,
    val you: Double,
    val them: Double,
)

/** On average how much higher you score than them (negative: you're milder... or stricter). */
data class Milder(
    val delta: Double,
    val n: Int,
)

data class Comparison(
    val match: Match,
    val milder: Milder?,
    /** Biggest differences first. */
    val fights: List<Duo>,
    /** Both 8 or higher, best first. */
    val bothFans: List<Duo>,
    /** They gave 8 or higher, you haven't answered: title to their score. */
    val tips: List<Pair<Long, Double>>,
)

/** "Vergelijk" (compare.html): two people's film scores side by side. */
object Compare {
    const val FAN = 8.0
    const val FIGHTS = 5
    const val LIST_MAX = 10
    private const val TENTHS = 10.0

    fun of(
        mine: Map<Long, Double>,
        theirs: Map<Long, Double>,
        answered: Set<Long>,
    ): Comparison {
        val shared = mine.keys.intersect(theirs.keys).map { Duo(it, mine.getValue(it), theirs.getValue(it)) }
        val milder =
            shared.takeIf { it.isNotEmpty() }?.let { duos ->
                Milder(Math.round(duos.map { it.you - it.them }.average() * TENTHS) / TENTHS, duos.size)
            }
        return Comparison(
            match = TasteMatch.of(mine, theirs),
            milder = milder,
            fights =
                shared
                    .sortedWith(
                        compareByDescending<Duo> {
                            kotlin.math.abs(it.you - it.them)
                        }.thenBy { it.titleId },
                    ).take(FIGHTS),
            bothFans =
                shared
                    .filter { it.you >= FAN && it.them >= FAN }
                    .sortedWith(compareByDescending<Duo> { it.you + it.them }.thenBy { it.titleId })
                    .take(LIST_MAX),
            tips =
                theirs
                    .filter { (title, score) -> score >= FAN && title !in answered && title !in mine }
                    .entries
                    .sortedWith(compareByDescending<Map.Entry<Long, Double>> { it.value }.thenBy { it.key })
                    .take(LIST_MAX)
                    .map { it.key to it.value },
        )
    }
}
