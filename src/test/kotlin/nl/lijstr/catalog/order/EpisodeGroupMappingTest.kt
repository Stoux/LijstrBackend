package nl.lijstr.catalog.order

import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroup
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupEpisode
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupPart
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class EpisodeGroupMappingTest {
    private val ours = (1..3).flatMap { s -> (1..4).map { e -> (s to e) to (s * 100L + e) } }.toMap()

    private fun part(
        name: String,
        order: Int,
        vararg eps: Pair<Int, Int>,
    ) = TmdbEpisodeGroupPart(
        name,
        name,
        order,
        eps.mapIndexed {
            i,
            (s, e),
            ->
            TmdbEpisodeGroupEpisode(i.toLong(), s, e, i)
        },
    )

    private fun group(vararg parts: TmdbEpisodeGroupPart) = TmdbEpisodeGroup("g", "Group", 3, parts.toList())

    @Test
    fun `parts become seasons and episodes are numbered by their order`() {
        val parts = listOf(part("Part 2", 2, 2 to 1, 2 to 2), part("Part 1", 1, 1 to 2, 1 to 1))
        val order = EpisodeGroupMapping.map(group(*parts.toTypedArray()), ours)
        assertEquals(
            listOf(OrderEntry(102, 1, 1), OrderEntry(101, 1, 2), OrderEntry(201, 2, 1), OrderEntry(202, 2, 2)),
            order.entries,
        )
        assertEquals(mapOf(1 to "Part 1", 2 to "Part 2"), order.seasonNames)
        assertEquals(0, order.missing)
    }

    @Test
    fun `a first part at order 0 moves everything up unless it holds specials`() {
        val shifted = EpisodeGroupMapping.map(group(part("Book One", 0, 1 to 1), part("Book Two", 1, 2 to 1)), ours)
        assertEquals(listOf(1, 2), shifted.entries.map { it.season })
        val specials = EpisodeGroupMapping.map(group(part("Specials", 0, 3 to 4), part("Season 1", 1, 1 to 1)), ours)
        assertEquals(listOf(0, 1), specials.entries.map { it.season })
        assertEquals(mapOf(0 to "Specials", 1 to "Season 1"), specials.seasonNames)
    }

    @Test
    fun `missing episodes keep their slot, doubles keep their first place`() {
        val order =
            EpisodeGroupMapping.map(
                group(part("A", 1, 1 to 1, 9 to 9, 1 to 2), part("B", 2, 1 to 1, 1 to 3)),
                ours,
            )
        assertEquals(listOf(OrderEntry(101, 1, 1), OrderEntry(102, 1, 3), OrderEntry(103, 2, 2)), order.entries)
        assertEquals(1, order.missing)
    }

    @Test
    fun `type codes read as words`() {
        assertEquals(
            listOf("original_air_date", "absolute", "dvd", "digital", "story_arc", "production", "tv", "other"),
            (1..8).map(EpisodeGroupMapping::typeName),
        )
    }
}
