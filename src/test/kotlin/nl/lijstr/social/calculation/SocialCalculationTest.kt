package nl.lijstr.social.calculation

import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SocialCalculationTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private val now = OffsetDateTime.of(2026, 12, 12, 20, 0, 0, 0, ZoneOffset.UTC)

    private fun entry(
        id: Long,
        kind: String,
        actor: Long,
        title: Long? = 1,
        season: Int? = null,
        hoursAgo: Long = 0,
    ) = FeedEntry(id, kind, actor, title, season, now.minusHours(hoursAgo))

    @Test
    fun `defaults, overrides and routing follow the settings matrix`() {
        val off = Channels(inbox = false, digest = false, push = false)
        val matrix = NotifyMatrix.resolve(mapOf("mention" to off, "nope" to off))

        assertEquals(off, matrix[Trigger.MENTION])
        assertEquals(Trigger.REPLY.defaults, matrix[Trigger.REPLY])
        assertEquals(Trigger.entries.size, matrix.size)
        assertEquals(
            mapOf("mention" to off),
            NotifyMatrix.overrides(mapOf("mention" to off, "reply" to Trigger.REPLY.defaults, "nope" to off)),
        )
        assertTrue(NotifyMatrix.route(Trigger.REPLY, matrix, hasDevice = true).push)
        assertFalse(NotifyMatrix.route(Trigger.REPLY, matrix, hasDevice = false).push)
        assertEquals(Trigger.BEHIND, Trigger.of("behind"))
        assertEquals(null, Trigger.of("nope"))
    }

    @Test
    fun `presets give their matrix and a hand-set matrix falls back to a preset when it matches`() {
        assertEquals(SpoilerPresets.NORMAL, SpoilerPresets.matrix(SpoilerPreset.NORMAL, null))
        assertEquals(SpoilerPresets.STRICT, SpoilerPresets.matrix(SpoilerPreset.STRICT, null))
        assertEquals(SpoilerPresets.NONE, SpoilerPresets.matrix(SpoilerPreset.NONE, null))
        assertEquals(SpoilerPresets.NORMAL, SpoilerPresets.matrix(SpoilerPreset.CUSTOM, null))
        val custom = SpoilerPresets.NORMAL.copy(ratings = Levels(show = false, season = false, episode = true))
        assertEquals(custom, SpoilerPresets.matrix(SpoilerPreset.CUSTOM, custom))
        assertEquals(SpoilerPreset.CUSTOM, SpoilerPresets.presetOf(custom))
        assertEquals(SpoilerPreset.STRICT, SpoilerPresets.presetOf(SpoilerPresets.STRICT))
        assertEquals(SpoilerPreset.NONE, SpoilerPresets.presetOf(SpoilerPresets.NONE))
        assertEquals(SpoilerPreset.NORMAL, SpoilerPresets.presetOf(SpoilerPresets.NORMAL))
        // Normal: comments hidden everywhere, ratings and reactions shown, stills only below the show.
        assertTrue(SpoilerPresets.NORMAL.comments.show)
        assertFalse(SpoilerPresets.NORMAL.ratings.episode)
        assertFalse(SpoilerPresets.NORMAL.stills.show)
        assertTrue(SpoilerPresets.STRICT.ratings.episode)
        assertEquals(SpoilerPreset.NORMAL, SpoilerPreset.of("weird"))
    }

    @Test
    fun `an episode run of one person on one day becomes one line`() {
        val entries =
            listOf(
                entry(5, Bundling.EPISODE, actor = 1, hoursAgo = 1),
                entry(4, "comment", actor = 2, hoursAgo = 2),
                entry(3, Bundling.EPISODE, actor = 1, hoursAgo = 3),
                entry(2, Bundling.EPISODE, actor = 2, hoursAgo = 4),
                entry(1, Bundling.EPISODE, actor = 1, hoursAgo = 30),
            )

        val groups = Bundling.bundle(entries, zone)

        assertEquals(listOf(5L, 4, 2, 1), groups.map { it.head.id })
        assertEquals(listOf(5L, 3), groups[0].children.map { it.id })
        assertTrue(groups[1].children.isEmpty())
    }

    @Test
    fun `scores by several people within three days collapse, one person alone does not`() {
        val entries =
            listOf(
                entry(6, Bundling.RATING, actor = 1, hoursAgo = 1),
                entry(5, Bundling.RATING, actor = 2, hoursAgo = 20),
                entry(4, Bundling.SEASON_RATING, actor = 3, season = 2, hoursAgo = 21),
                entry(3, Bundling.RATING, actor = 3, hoursAgo = 100),
                entry(2, Bundling.RATING, actor = 4, title = 9, hoursAgo = 5),
                entry(1, Bundling.RATING, actor = 4, title = 9, hoursAgo = 6),
            )

        val groups = Bundling.bundle(entries, zone)

        assertEquals(listOf(6L, 4, 3, 2, 1), groups.map { it.head.id })
        assertEquals(listOf(6L, 5), groups[0].children.map { it.id })
        assertTrue(groups.drop(1).all { it.children.isEmpty() })
    }

    @Test
    fun `a digest goes out on your day once the interval has passed`() {
        val monday = LocalDate.of(2026, 12, 14)

        assertTrue(DigestSchedule.isDue(DigestInterval.WEEKLY, 1, monday.minusDays(7), monday))
        assertFalse(DigestSchedule.isDue(DigestInterval.WEEKLY, 2, null, monday))
        assertTrue(DigestSchedule.isDue(DigestInterval.WEEKLY, null, null, monday))
        assertFalse(DigestSchedule.isDue(DigestInterval.FORTNIGHTLY, 1, monday.minusDays(7), monday))
        assertTrue(DigestSchedule.isDue(DigestInterval.FORTNIGHTLY, 1, monday.minusDays(14), monday))
        assertTrue(DigestSchedule.isDue(DigestInterval.MONTHLY, 14, monday.minusMonths(1), monday))
        assertFalse(DigestSchedule.isDue(DigestInterval.MONTHLY, 15, null, monday))
        assertTrue(DigestSchedule.isDue(DigestInterval.MONTHLY, null, null, monday.withDayOfMonth(1)))
        assertFalse(DigestSchedule.isDue(DigestInterval.OFF, 1, null, monday))
        assertEquals(DigestInterval.FORTNIGHTLY, DigestInterval.of(null))
        assertEquals(
            listOf(DigestSection.YOURS, DigestSection.SERIES),
            DigestSchedule.sections(
                mapOf(
                    DigestSection.SERIES to true,
                    DigestSection.YOURS to true,
                    DigestSection.GROUP to false,
                ),
            ),
        )
    }
}
