package nl.lijstr.integrations.playback

import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackRulesTest {
    private val at = Instant.parse("2026-12-10T21:00:00Z")
    private val empty = PlaybackContext(emptyList(), emptyList(), null)

    @Test
    fun `finished means scrobbled or at least 90 percent`() {
        assertTrue(PlaybackRules.finished(true, null, null))
        assertTrue(PlaybackRules.finished(false, 90, 100))
        assertTrue(PlaybackRules.finished(null, 100, 100))
        assertFalse(PlaybackRules.finished(false, 89, 100))
        assertFalse(PlaybackRules.finished(null, null, 100))
        assertFalse(PlaybackRules.finished(null, 50, null))
        assertFalse(PlaybackRules.finished(null, 50, 0))
    }

    @Test
    fun `a first play starts a suggestion`() {
        assertEquals(PlaybackDecision.New, PlaybackRules.decide(at, empty))
    }

    @Test
    fun `the same play seen twice within the window is skipped`() {
        val context = empty.copy(earlierPlays = listOf(at.minus(Duration.ofHours(20))))
        assertEquals(PlaybackDecision.Skip("same playback"), PlaybackRules.decide(at, context))
        val nextDay = empty.copy(earlierPlays = listOf(at.minus(Duration.ofHours(25))))
        assertEquals(PlaybackDecision.New, PlaybackRules.decide(at, nextDay))
    }

    @Test
    fun `a rewatch on another day counts again`() {
        val context = empty.copy(earlierPlays = listOf(at.minus(Duration.ofDays(30))))
        assertEquals(PlaybackDecision.New, PlaybackRules.decide(at, context))
    }

    @Test
    fun `a watch the user logged around the same time is skipped`() {
        val context = empty.copy(watches = listOf(at.plus(Duration.ofHours(1))))
        assertEquals(PlaybackDecision.Skip("already logged"), PlaybackRules.decide(at, context))
        val older = empty.copy(watches = listOf(at.minus(Duration.ofDays(2))))
        assertEquals(PlaybackDecision.New, PlaybackRules.decide(at, older))
    }

    @Test
    fun `episodes join the open suggestion of their show`() {
        val context = empty.copy(openSuggestion = OpenSuggestion(7, listOf(1, 2)))
        assertEquals(PlaybackDecision.Join(7), PlaybackRules.decide(at, context))
    }

    @Test
    fun `joining keeps order and drops doubles`() {
        assertEquals(listOf(1L, 2L, 3L), PlaybackRules.join(listOf(1, 2), 3))
        assertEquals(listOf(1L, 2L), PlaybackRules.join(listOf(1, 2), 2))
        assertEquals(listOf(1L, 2L), PlaybackRules.join(listOf(1, 2), null))
    }

    @Test
    fun `outcomes add up per reason`() {
        val total =
            PlaybackOutcome(suggested = 1) + PlaybackOutcome.skip("no access") + PlaybackOutcome.skip("no access") +
                PlaybackOutcome(joined = 2, logged = 1)
        assertEquals(mapOf("suggested" to 1, "joined" to 2, "logged" to 1, "no access" to 2), total.summary())
    }
}
