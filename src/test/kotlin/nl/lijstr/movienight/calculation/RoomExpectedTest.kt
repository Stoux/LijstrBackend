package nl.lijstr.movienight.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RoomExpectedTest {
    @Test
    fun `the room's mean Verwacht, IMDb alone for someone without scores`() {
        // Person 1 scores like person 2, a point lower; person 3 has no scores at all.
        val shared =
            (100L..124L).flatMap { t ->
                listOf(RoomScore(1, t, 6.0 + t % 3, 7.0), RoomScore(2, t, 7.0 + t % 3, 7.0))
            }
        val scores = shared + RoomScore(2, 1, 9.0, 8.0)
        val titles = mapOf(1L to 6.0, 2L to null)
        val one = RoomExpected.of(listOf(1L), setOf(1L, 2L), scores, titles)
        // 70 % of (own mean 7.0 + 2's deviation 9.0 - 8.04) + 30 % of (IMDb 6.0 + offset 0.0).
        assertEquals(7.4, one[1L])
        assertNull(one[2L])
        val alone = RoomExpected.of(listOf(3L), setOf(1L, 2L), scores, titles)
        assertEquals(6.0, alone[1L])
        assertEquals(6.7, RoomExpected.of(listOf(1L, 3L), setOf(1L, 2L), scores, titles)[1L]!!, 0.001)
    }
}
