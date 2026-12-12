package nl.lijstr.social.calculation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InboxKindsTest {
    @Test
    fun `every kind has its tab and matrix row`() {
        assertEquals(InboxSection.YOURS, InboxKind.of("reaction")?.section)
        assertEquals(Trigger.REMINDER, InboxKind.of("reminder_season")?.trigger)
        assertEquals(setOf(InboxKind.NEW_EPISODE, InboxKind.NEW_SEASON), InboxKind.of(InboxSection.EPISODES))
        assertEquals(InboxSection.WITH, InboxSection.of("with"))
        assertNull(InboxSection.of("all"))
        assertNull(InboxKind.of("nope"))
    }

    @Test
    fun `a bundle keeps people newest first, once, and counts the rest`() {
        val actors = InboxActors.add(InboxActors.add(InboxActors.add(listOf(1, 2), 3), 1), null)

        assertEquals(listOf(1L, 3L, 2L), actors)
        assertEquals(0, InboxActors.more(actors))
        assertEquals(2, InboxActors.more(listOf(1, 2, 3, 4, 5)))
    }
}
