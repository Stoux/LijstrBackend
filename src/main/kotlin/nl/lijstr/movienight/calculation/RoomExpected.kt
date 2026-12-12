package nl.lijstr.movienight.calculation

import nl.lijstr.opinions.calculation.Expected
import nl.lijstr.opinions.calculation.Habits
import nl.lijstr.opinions.calculation.OtherScore
import nl.lijstr.opinions.calculation.TasteMatch

/** One latest film score; [imdb] is the title's IMDb rating. */
data class RoomScore(
    val userId: Long,
    val titleId: Long,
    val score: Double,
    val imdb: Double?,
)

/**
 * The room's Verwacht per title (calculations.md §4, the same `Expected` the title pages use):
 * every account member's expected score against the group's film sharers, averaged. Only orders
 * the deck and Samen kijken; never shown there.
 */
object RoomExpected {
    fun of(
        room: Collection<Long>,
        sharers: Collection<Long>,
        scores: Collection<RoomScore>,
        titles: Map<Long, Double?>,
    ): Map<Long, Double> {
        val byUser = scores.groupBy { it.userId }.mapValues { (_, ss) -> ss.associate { it.titleId to it.score } }
        val means = byUser.mapValues { (_, ss) -> ss.values.average() }
        val byTitle = scores.filter { it.userId in sharers }.groupBy { it.titleId }
        val perPerson =
            room.map { me ->
                val mine = byUser[me].orEmpty()
                val mean = means[me]
                // Without own scores there's no scale to shift the group onto: IMDb alone.
                val habits = Habits(mean ?: 0.0, offset(scores.filter { it.userId == me }))
                val matches =
                    sharers.filter { it != me }.associateWith {
                        TasteMatch
                            .of(
                                mine,
                                byUser[it].orEmpty(),
                            ).pct
                    }
                titles.mapValues { (title, imdb) ->
                    val others =
                        if (mean == null) {
                            emptyList()
                        } else {
                            byTitle[title].orEmpty().filter { it.userId != me }.map {
                                OtherScore(it.score, means.getValue(it.userId), matches[it.userId])
                            }
                        }
                    Expected.of(habits, others, imdb)
                }
            }
        return titles.keys
            .associateWith { t -> perPerson.mapNotNull { it[t] } }
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, values) -> values.average() }
    }

    private fun offset(mine: List<RoomScore>): Double? =
        mine.mapNotNull { s -> s.imdb?.let { s.score - it } }.takeIf { it.isNotEmpty() }?.average()
}
