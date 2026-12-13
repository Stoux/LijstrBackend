package nl.lijstr.movienight.calculation

import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TallyTest {
    private val order = mapOf(10L to 0, 11L to 1, 12L to 2)

    @Test
    fun `a match is everyone in the room saying yes`() {
        val votes =
            mapOf(
                10L to mapOf(1L to true, 2L to true, 3L to true),
                11L to mapOf(1L to true, 2L to false, 3L to true),
                12L to mapOf(1L to true, 2L to true),
            )
        assertEquals(listOf(10L), Tally.of(votes, setOf(1, 2, 3), order).matches)
        // Someone left: their votes don't count, and nobody waits for them.
        assertEquals(listOf(10L, 12L), Tally.of(votes, setOf(1, 2), order).matches)
        assertEquals(TallyResult(emptyList(), emptyList()), Tally.of(votes, emptySet(), order))
    }

    @Test
    fun `bijna shows all-but-one yes once someone made 30 swipes`() {
        val few = mapOf(11L to mapOf(1L to true, 2L to false, 3L to true))
        assertEquals(emptyList(), Tally.of(few, setOf(1, 2, 3), order).almost)
        val many =
            (100L..129L).associateWith { mapOf(1L to false) } +
                mapOf(11L to mapOf(1L to true, 2L to false, 3L to true), 12L to mapOf(1L to true, 2L to true))
        val tally = Tally.of(many, setOf(1, 2, 3), order)
        assertEquals(listOf(Almost(11, 2), Almost(12, 2)), tally.almost)
        assertEquals(emptyList(), Tally.of(many, setOf(1), order).almost)
    }

    @Test
    fun `samen kijken counts exact combinations and drops what anyone saw`() {
        val users = listOf(1L, 2L, 3L)
        val wants =
            mapOf(
                10L to setOf(1L, 2L, 3L),
                11L to setOf(1L),
                12L to setOf(2L, 3L),
                13L to setOf(1L, 2L),
                14L to setOf(9L),
            )
        val seen = mapOf(13L to setOf(3L))
        val titles = Together.of(users, wants, seen, mapOf(11L to 8.0, 12L to 7.0))
        assertEquals(listOf(TogetherTitle(10, 7, 3), TogetherTitle(12, 6, 2), TogetherTitle(11, 1, 1)), titles)
        assertEquals(mapOf(1 to 1, 6 to 1, 7 to 1), Together.counts(titles))
    }

    @Test
    fun `codes read out loud and parse leniently`() {
        val code = Codes.random(Random(42))
        assertTrue(Regex("[A-Z]+-[A-Z]+-[A-Z]+-\\d{3}").matches(code), code)
        assertEquals(code, Codes.normalize(code.lowercase().replace('-', ' ')))
        assertEquals(code, Codes.normalize(code.replace("-", "")))
        assertEquals("KAAS-DROP-WAFEL-427", Codes.normalize(" kaas_drop  Wafel-427 "))
        assertEquals("KAAS-DROP-WAFEL-007", Codes.normalize("kaasdropwafel007"))
        assertEquals("NOPE-00", Codes.normalize("nope 00"))
        // Codes from before the longer format still parse.
        assertEquals("KAAS-42", Codes.normalize("kaas42"))
        // Seeded: unseeded, 1000 draws from 2.6 × 10⁸ codes collide about once in 500 runs.
        val seeded = Random(7)
        val batch = List(1000) { Codes.random(seeded) }.toSet()
        assertEquals(1000, batch.size, "random codes don't repeat in a small batch")
    }

    @Test
    fun `the word list splits run-together codes one way only`() {
        val words = Codes.WORDS
        assertEquals(64, words.toSet().size)
        assertTrue(words.all { w -> w.all { it in 'A'..'Z' } })
        val composed = words.filter { w -> words.any { a -> a != w && w.startsWith(a) && w.removePrefix(a) in words } }
        assertEquals(emptyList(), composed)
    }
}
