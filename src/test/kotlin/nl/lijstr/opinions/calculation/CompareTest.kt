package nl.lijstr.opinions.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompareTest {
    @Test
    fun `fights, both fans and tips from two people's scores`() {
        val mine = mapOf(1L to 9.0, 2L to 8.0, 3L to 4.0, 4L to 7.0)
        val theirs = mapOf(1L to 8.5, 2L to 3.0, 3L to 9.0, 4L to 7.0, 5L to 9.5, 6L to 8.0, 7L to 6.0)

        val result = Compare.of(mine, theirs, answered = setOf(6L))

        assertEquals(listOf(2L, 3L, 1L, 4L), result.fights.map { it.titleId })
        assertEquals(listOf(1L), result.bothFans.map { it.titleId })
        assertEquals(listOf(5L to 9.5), result.tips)
        assertEquals(Milder(0.1, 4), result.milder)
        assertNull(result.match.pct)
        assertEquals(4, result.match.n)
        assertNull(Compare.of(mine, emptyMap(), emptySet()).milder)
    }
}
