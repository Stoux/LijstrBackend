package nl.lijstr.movienight.calculation

/** A title most of the room wants: all but one said yes. */
data class Almost(
    val titleId: Long,
    val yes: Int,
)

data class TallyResult(
    /** Everyone in the room said yes, in deck order. */
    val matches: List<Long>,
    /** All but one said yes; only once someone made [Tally.ALMOST_FROM] swipes. */
    val almost: List<Almost>,
)

/** Matches are derived from the votes, never stored. */
object Tally {
    const val ALMOST_FROM = 30

    /**
     * [votes] per title: member id to yes/no. [members] = who's in the room now; a leaver's votes
     * don't count. [order] = deck positions, so matches come in the order they were dealt.
     */
    fun of(
        votes: Map<Long, Map<Long, Boolean>>,
        members: Set<Long>,
        order: Map<Long, Int>,
    ): TallyResult {
        if (members.isEmpty()) return TallyResult(emptyList(), emptyList())
        val yes = votes.mapValues { (_, byMember) -> byMember.count { (m, v) -> v && m in members } }
        val byPosition = compareBy<Long> { order[it] ?: Int.MAX_VALUE }
        val matches = yes.filterValues { it == members.size }.keys.sortedWith(byPosition)
        val swipes = members.maxOf { m -> votes.values.count { m in it } }
        val almost =
            if (members.size < 2 || swipes < ALMOST_FROM) {
                emptyList()
            } else {
                yes
                    .filterValues { it == members.size - 1 }
                    .keys
                    .sortedWith(byPosition)
                    .map { Almost(it, members.size - 1) }
            }
        return TallyResult(matches, almost)
    }
}
