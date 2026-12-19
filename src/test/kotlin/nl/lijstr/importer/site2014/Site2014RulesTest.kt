package nl.lijstr.importer.site2014

import org.junit.jupiter.api.Test
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Site2014RulesTest {
    private val show = Show2014(1, "tt1", seasons = 3)

    private fun row(
        gezien: String,
        season: String = "",
        rating: Int = 0,
        comment: String = "",
    ) = Row2014("proef", 1, gezien, season, rating, comment)

    @Test
    fun `seen lines say how far, as of then`() {
        assertEquals(
            Plan2014(Site2014Rules.SEEN_ALL, "yes", "all", seasons = 3),
            Site2014Rules.plan(row("J", "3"), show),
        )
        assertEquals(Site2014Rules.SEEN_ALL, Site2014Rules.plan(row("J", "5"), show).kind)
        assertEquals(
            Plan2014(Site2014Rules.SEEN_UPTO, "yes", "upto", upto = 2, seasons = 3),
            Site2014Rules.plan(row("J", "2"), show),
        )
        assertEquals("tv", Site2014Rules.plan(row("J", "TV"), show).progress)
        assertEquals(
            Plan2014(Site2014Rules.SEEN_UNSURE, "yes", "unsure", seasons = 3),
            Site2014Rules.plan(row("J", "?"), show),
        )
    }

    @Test
    fun `nee, NNI, the comment and the symbol hint`() {
        assertEquals(
            Plan2014(
                Site2014Rules.NOT_SEEN,
                "no",
                seasons = 3,
                hint = "--/-",
                startScore = BigDecimal("3.7"),
                comment = "Niks",
            ),
            Site2014Rules.plan(row("N", rating = 4, comment = " Niks "), show),
        )
        assertEquals(Plan2014(Site2014Rules.NNI, comment = "x"), Site2014Rules.plan(row("/", comment = "x"), show))
        assertTrue(Site2014Rules.plan(row("/"), show).empty)
        assertFalse(Site2014Rules.plan(row("/", comment = "x"), show).empty)
        val rated = Site2014Rules.plan(row("J", "1", 9, "Goed"), show)
        assertEquals("++" to BigDecimal("8.2"), rated.hint to rated.startScore)
        assertEquals("Goed", rated.comment)
        val unknown = Site2014Rules.plan(row("J", "1", 99), show)
        assertEquals("?" to null, unknown.hint to unknown.startScore)
        assertNull(Site2014Rules.plan(row("J", "1"), show).hint)
    }

    @Test
    fun `a show counts once someone says something else than nee`() {
        fun wanted(vararg rows: Row2014) = Site2014Rules.wanted(listOf(show), rows.toList()).isNotEmpty()

        assertFalse(wanted(row("N"), row("N", rating = 3, comment = "Niks"), row("/")))
        assertTrue(wanted(row("N"), row("J", "?")))
        assertTrue(wanted(row("N"), row("/", comment = "Ooit eens")))
        assertFalse(wanted())
    }

    @Test
    fun `the eleven steps run from 1 to 10`() {
        assertEquals("---", Site2014Rules.hint(1))
        assertEquals("+/-", Site2014Rules.hint(6))
        assertEquals("+++", Site2014Rules.hint(11))
        assertEquals(BigDecimal("1.0"), Site2014Rules.startScore(1))
        assertEquals(BigDecimal("5.5"), Site2014Rules.startScore(6))
        assertEquals(BigDecimal("10.0"), Site2014Rules.startScore(11))
        assertNull(Site2014Rules.startScore(0))
        assertNull(Site2014Rules.hint(12))
    }
}
