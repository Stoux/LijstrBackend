package nl.lijstr.importer.site2014

import org.junit.jupiter.api.Test
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Site2014RulesTest {
    private val show = Show2014(1, "tt1", seasons = 3)

    private fun row(
        gezien: String,
        season: String = "",
        rating: Int = 0,
        comment: String = "",
    ) = Row2014("proef", 1, gezien, season, rating, comment)

    @Test
    fun `seen lines become season states as of then`() {
        assertEquals(
            Plan2014(Site2014Rules.SEEN_ALL, "yes", mapOf(1 to "all", 2 to "all", 3 to "all")),
            Site2014Rules.plan(row("J", "3"), show),
        )
        assertEquals(Site2014Rules.SEEN_ALL, Site2014Rules.plan(row("J", "5"), show).kind)
        assertEquals(
            Plan2014(Site2014Rules.SEEN_UPTO, "yes", mapOf(1 to "all", 2 to "all")),
            Site2014Rules.plan(row("J", "2"), show),
        )
        assertEquals(mapOf(1 to "some", 2 to "some", 3 to "some"), Site2014Rules.plan(row("J", "TV"), show).seasons)
        assertEquals(
            Plan2014(Site2014Rules.SEEN_UNSURE, "yes", mapOf(1 to "unsure", 2 to "unsure", 3 to "unsure")),
            Site2014Rules.plan(row("J", "?"), show),
        )
    }

    @Test
    fun `nee, NNI, the comment and the symbol hint`() {
        assertEquals(
            Plan2014(Site2014Rules.NOT_SEEN, "no", review = "Niks"),
            Site2014Rules.plan(row("N", rating = 4, comment = " Niks "), show),
        )
        assertEquals(Plan2014(Site2014Rules.NNI, null), Site2014Rules.plan(row("/", comment = "x"), show))
        val rated = Site2014Rules.plan(row("J", "1", 9, "Goed"), show)
        assertEquals("++" to BigDecimal("8.2"), rated.hint to rated.startScore)
        assertEquals("Goed", rated.review)
        val unknown = Site2014Rules.plan(row("J", "1", 99), show)
        assertEquals("?" to null, unknown.hint to unknown.startScore)
        assertNull(Site2014Rules.plan(row("J", "1"), show).hint)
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
