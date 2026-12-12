package nl.lijstr.opinions

import nl.lijstr.opinions.taste.Taste
import org.springframework.stereotype.Service

/** Verwacht for other modules (Filmavond deck, Samen kijken), on top of the title pages' own maths. */
@Service
class Expectations(
    private val taste: Taste,
) {
    /** Per title, the mean Verwacht over [userIds] who have one; titles nobody has one for are left out. */
    fun forRoom(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Long, Double> {
        if (titleIds.isEmpty()) return emptyMap()
        val each = userIds.distinct().map { taste.expected(it, titleIds) }
        return titleIds
            .associateWith { t -> each.mapNotNull { it[t] } }
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, values) -> values.average() }
    }
}
