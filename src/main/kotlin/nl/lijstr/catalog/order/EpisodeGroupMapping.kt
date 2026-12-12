package nl.lijstr.catalog.order

import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroup

/** Where an episode sits in a group order. */
data class OrderEntry(
    val episodeId: Long,
    val season: Int,
    val number: Int,
)

data class GroupOrder(
    val entries: List<OrderEntry>,
    /** Effective season number to the part's name. */
    val seasonNames: Map<Int, String>,
    /** Group episodes we don't have (not synced yet, or TMDB data drift). */
    val missing: Int,
)

/**
 * Maps a TMDB episode group onto our episodes. Parts become seasons by their `order`; a part at
 * order 0 only stays season 0 when it holds specials, otherwise everything moves up one so the
 * first part is season 1. Episodes are numbered 1.. by their order within the part. An episode
 * listed twice keeps its first place.
 */
object EpisodeGroupMapping {
    fun map(
        group: TmdbEpisodeGroup,
        /** Our episode id per aired (season, number). */
        ours: Map<Pair<Int, Int>, Long>,
    ): GroupOrder {
        val parts = group.groups.sortedBy { it.order }
        val shift = if (parts.any { it.order == 0 && !specials(it.name) }) 1 else 0
        val placed = mutableSetOf<Long>()
        var missing = 0
        val entries =
            parts.flatMap { part ->
                part.episodes.sortedBy { it.order }.withIndex().mapNotNull { (i, e) ->
                    val id = ours[e.seasonNumber to e.episodeNumber]
                    if (id == null) missing++
                    id?.takeIf { placed.add(it) }?.let { OrderEntry(it, part.order + shift, i + 1) }
                }
            }
        return GroupOrder(entries, parts.associate { it.order + shift to it.name }, missing)
    }

    private fun specials(name: String) = name.contains("special", ignoreCase = true)

    /** TMDB's group type code as a word for the API. */
    fun typeName(type: Int): String =
        when (type) {
            ORIGINAL -> "original_air_date"
            ABSOLUTE -> "absolute"
            DVD -> "dvd"
            DIGITAL -> "digital"
            STORY_ARC -> "story_arc"
            PRODUCTION -> "production"
            TV -> "tv"
            else -> "other"
        }

    private const val ORIGINAL = 1
    private const val ABSOLUTE = 2
    private const val DVD = 3
    private const val DIGITAL = 4
    private const val STORY_ARC = 5
    private const val PRODUCTION = 6
    private const val TV = 7
}
