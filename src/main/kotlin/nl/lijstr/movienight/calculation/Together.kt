package nl.lijstr.movienight.calculation

/** A title someone in the selection wants; [mask] bit i = `users[i]` has it on Wil zien. */
data class TogetherTitle(
    val titleId: Long,
    val mask: Int,
    val n: Int,
)

/**
 * Samen kijken (watch-together prototype): what the selected people want and nobody of them saw.
 * Bookmarks drive it; seen by anyone selected = out. Most wanted first, then Verwacht.
 */
object Together {
    const val MAX_PEOPLE = 16

    fun of(
        users: List<Long>,
        wants: Map<Long, Set<Long>>,
        seen: Map<Long, Set<Long>>,
        expected: Map<Long, Double>,
    ): List<TogetherTitle> {
        val index = users.withIndex().associate { (i, u) -> u to i }
        return wants
            .filter { (title, who) -> who.any { it in index } && seen[title].orEmpty().none { it in index } }
            .map { (title, who) ->
                val bits = who.mapNotNull { index[it] }
                TogetherTitle(title, bits.fold(0) { acc, i -> acc or (1 shl i) }, bits.size)
            }.sortedWith(
                compareByDescending<TogetherTitle> { it.n }
                    .thenByDescending { expected[it.titleId] ?: 0.0 }
                    .thenBy { it.titleId },
            )
    }

    /** Titles per exact combination of people, for the Venn regions. */
    fun counts(titles: List<TogetherTitle>): Map<Int, Int> = titles.groupingBy { it.mask }.eachCount().toSortedMap()
}
