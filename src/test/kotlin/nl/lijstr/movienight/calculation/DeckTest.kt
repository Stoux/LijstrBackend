package nl.lijstr.movienight.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeckTest {
    private val drama = 18
    private val horror = 27
    private val comedy = 35

    private fun c(
        id: Long,
        source: Source = Source.GROUP,
        runtime: Int? = 100,
        genres: List<Int> = listOf(drama),
        now: Boolean = true,
        wants: Int = 0,
        seenBy: Int = 0,
        mean: Double? = null,
        expected: Double? = null,
    ) = Candidate(id, source, runtime, genres, now, wants, seenBy, mean, expected)

    @Test
    fun `the strictest answer wins`() {
        val combined =
            Answers.combine(
                listOf(
                    Answers(SeenRule.ANY, listOf(comedy), emptyList(), Length.LONG, Where.ANY),
                    Answers(SeenRule.GOOD, listOf(drama), listOf(horror), Length.NORMAL, Where.NOW),
                    Answers(SeenRule.NEW, listOf(comedy), emptyList(), Length.LONG, Where.ANY),
                ),
            )
        assertEquals(Answers(SeenRule.NEW, listOf(drama, comedy), listOf(horror), Length.NORMAL, Where.NOW), combined)
        assertEquals(Answers(), Answers.combine(emptyList()))
    }

    @Test
    fun `hard rules always hold`() {
        val new = Answers(seen = SeenRule.NEW, noGenres = listOf(horror))
        assertTrue(Deck.hard(c(1), new))
        assertFalse(Deck.hard(c(1, seenBy = 1), new))
        assertFalse(Deck.hard(c(1, genres = listOf(drama, horror)), new))
        val good = Answers(seen = SeenRule.GOOD)
        assertTrue(Deck.hard(c(1, seenBy = 2, mean = 7.5), good))
        assertFalse(Deck.hard(c(1, seenBy = 2, mean = 7.4), good))
        assertFalse(Deck.hard(c(1, seenBy = 2), good))
        assertTrue(Deck.hard(c(1, seenBy = 2), Answers()))
    }

    @Test
    fun `soft filters drop one by one`() {
        val strict = Answers(genres = listOf(comedy), length = Length.SHORT, where = Where.NOW)
        val off = c(1, runtime = 150, genres = listOf(drama), now = false)
        assertEquals(listOf(false, false, false, true), (0..3).map { Deck.soft(off, strict, it) })
        assertTrue(Deck.soft(c(2, runtime = 105, genres = listOf(comedy)), strict, 0))
        assertTrue(Deck.soft(c(3, runtime = null, genres = listOf(comedy)), strict, 0))
        assertTrue(Deck.soft(off, Answers(), 0))
    }

    @Test
    fun `order is wants, then group, then discover, by wanted and Verwacht`() {
        val cards =
            listOf(
                c(1, Source.DISCOVER, expected = 9.0),
                c(2, Source.GROUP, expected = 6.0),
                c(3, Source.GROUP, expected = 8.0),
                c(4, Source.WANTS, wants = 1, expected = 5.0),
                c(5, Source.WANTS, wants = 2, expected = 4.0),
                c(6, Source.GROUP),
            )
        val (next, level) = Deck.next(cards, Answers(), emptySet(), 0, 10)
        assertEquals(listOf(5L, 4L, 3L, 2L, 6L, 1L), next.map { it.titleId })
        assertEquals(Deck.MAX_WIDENED, level)
    }

    @Test
    fun `widens quietly when the strict pool runs dry, never past the hard rules`() {
        val answers = Answers(seen = SeenRule.NEW, genres = listOf(comedy), length = Length.SHORT)
        val cards =
            listOf(
                c(1, genres = listOf(comedy), runtime = 90),
                c(2, genres = listOf(drama), runtime = 90),
                c(3, genres = listOf(comedy), runtime = 140),
                c(4, genres = listOf(comedy), seenBy = 1),
            )
        assertEquals(
            listOf(1L) to 0,
            Deck.next(cards, answers, emptySet(), 0, 1).let { (c, l) ->
                c.map { it.titleId } to
                    l
            },
        )
        val (wider, level) = Deck.next(cards, answers, setOf(1L), 0, 2)
        assertEquals(listOf(2L, 3L), wider.map { it.titleId })
        assertEquals(2, level)
        val (rest, end) = Deck.next(cards, answers, setOf(1L, 2L, 3L), level, 5)
        assertEquals(emptyList(), rest)
        assertEquals(Deck.MAX_WIDENED, end)
        assertEquals(Source.DISCOVER, Source.of("discover"))
    }
}
