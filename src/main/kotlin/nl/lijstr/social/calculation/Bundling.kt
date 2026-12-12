package nl.lijstr.social.calculation

import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId

/** What bundling needs of one activity row. */
data class FeedEntry(
    val id: Long,
    val kind: String,
    val actor: Long,
    val titleId: Long?,
    val season: Int?,
    val at: OffsetDateTime,
)

/** A feed line: one entry, or several collapsed under the newest ([head]). */
data class FeedGroup(
    val head: FeedEntry,
    /** All entries in the bundle, newest first (head included); empty when not bundled. */
    val children: List<FeedEntry>,
)

/** Feed bundling (OPEN-QUESTIONS 20): episode runs and several people scoring the same thing. */
object Bundling {
    const val EPISODE = "episode"
    const val RATING = "rating"
    const val SEASON_RATING = "season_rating"
    val RATING_WINDOW: Duration = Duration.ofDays(3)

    /**
     * [entries] newest first. One person's episodes of one show on one (Amsterdam) day become one
     * line; score-only ratings of the same title or season by two or more people within three
     * days of the newest become one line. Everything else stays as it is, in order.
     */
    fun bundle(
        entries: List<FeedEntry>,
        zone: ZoneId,
    ): List<FeedGroup> {
        val groups = mutableListOf<MutableList<FeedEntry>>()
        val open = mutableMapOf<String, MutableList<FeedEntry>>()
        entries.forEach { entry ->
            val key = key(entry, zone)
            val group = key?.let(open::get)?.takeIf { fits(it.first(), entry) }
            if (group != null) {
                group += entry
            } else {
                val fresh = mutableListOf(entry)
                groups += fresh
                key?.let { open[it] = fresh }
            }
        }
        return groups.flatMap { group ->
            val people = group.map { it.actor }.toSet().size
            when {
                group.size == 1 -> listOf(FeedGroup(group.single(), emptyList()))
                group.first().kind != EPISODE && people < 2 -> group.map { FeedGroup(it, emptyList()) }
                else -> listOf(FeedGroup(group.first(), group.toList()))
            }
        }
    }

    private fun key(
        entry: FeedEntry,
        zone: ZoneId,
    ): String? =
        when (entry.kind) {
            EPISODE -> "e:${entry.actor}:${entry.titleId}:${entry.at.atZoneSameInstant(zone).toLocalDate()}"
            RATING, SEASON_RATING -> "r:${entry.titleId}:${entry.season}"
            else -> null
        }

    private fun fits(
        head: FeedEntry,
        entry: FeedEntry,
    ): Boolean = head.kind == EPISODE || Duration.between(entry.at, head.at) <= RATING_WINDOW
}
