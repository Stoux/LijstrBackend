package nl.lijstr.opinions.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReactionsTest {
    @Test
    fun `fixed row first in its order, then free picks by count, with your own marked`() {
        val rows = listOf(1L to "🎉", 2L to "😴", 3L to "🔥", 1L to "🦄", 4L to "🦄", 2L to "🔥")

        val summary = Reactions.summarize(rows, viewer = 2)

        assertEquals(listOf("🔥", "😴", "🦄", "🎉"), summary.map { it.emoji })
        assertEquals(listOf(2, 1, 2, 1), summary.map { it.count })
        assertEquals(listOf(true, true, false, false), summary.map { it.mine })
        assertTrue(Reactions.summarize(rows, viewer = null).none { it.mine })
    }

    @Test
    fun `emoji only, and mentions are usernames not e-mail addresses`() {
        assertTrue(Reactions.isEmoji("🔥"))
        assertTrue(Reactions.isEmoji("👩‍👩‍👧"))
        assertTrue(Reactions.isEmoji("1️⃣"))
        assertTrue(Reactions.isEmoji("ℹ️"))
        assertFalse(Reactions.isEmoji("1"))
        assertFalse(Reactions.isEmoji("ok"))
        assertFalse(Reactions.isEmoji(" "))
        assertTrue(Reactions.isEmoji("🇳🇱"))
        assertTrue(Reactions.isEmoji("#️⃣"))
        assertTrue(Reactions.isEmoji("👍🏽"))
        assertFalse(Reactions.isEmoji("<>"))
        assertFalse(Reactions.isEmoji("!!!"))
        assertEquals(
            setOf("kim", "bas.v"),
            Reactions.mentions("@Kim zag je dit? Ook voor @bas.v. Mail naar iemand@voorbeeld.nl, @x is te kort"),
        )
        assertEquals(emptySet(), Reactions.mentions("geen mentions"))
    }
}
