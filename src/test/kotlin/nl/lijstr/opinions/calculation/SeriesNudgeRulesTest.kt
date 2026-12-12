package nl.lijstr.opinions.calculation

import nl.lijstr.watching.calculation.Ep
import nl.lijstr.watching.calculation.EpisodeRef
import nl.lijstr.watching.calculation.ShowStatus
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals

class SeriesNudgeRulesTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private val today = LocalDate.of(2026, 12, 12)
    private val s1 = (1..3).map { EpisodeRef(10L + it, 1, it, today.minusWeeks(5L - it)) }
    private val s2e1 = EpisodeRef(21, 2, 1, today)

    private fun facts(
        status: ShowStatus? = ShowStatus.WATCHING,
        last: Ep? = Ep(13, 1, 3),
        daysAgo: Long = 1,
        seen: Set<Long> = s1.map { it.id }.toSet(),
        rated: Set<Int> = emptySet(),
        episodes: List<EpisodeRef> = s1 + s2e1,
    ) = NudgeFacts(
        7,
        status,
        last,
        today.minusDays(daysAgo).atStartOfDay().atOffset(ZoneOffset.UTC),
        episodes,
        seen,
        rated,
    )

    private fun kinds(facts: NudgeFacts) = SeriesNudgeRules.of(facts, today, zone).map { it.kind }

    @Test
    fun `an episode out today tells followers, a new season tells those who stopped`() {
        assertEquals(listOf("new_episode", "reminder_season"), kinds(facts()))
        assertEquals("ep:7:$today", SeriesNudgeRules.of(facts(), today, zone).first().key)
        assertEquals(listOf("new_season", "reminder_season"), kinds(facts(status = ShowStatus.STOPPED)))
        assertEquals(
            emptyList(),
            kinds(facts(status = ShowStatus.ARCHIVED, episodes = s1 + EpisodeRef(22, 2, 2, today), rated = setOf(1))),
        )
        assertEquals(emptyList(), kinds(facts(episodes = s1 + EpisodeRef(0, 0, 1, today), rated = setOf(1))))
    }

    @Test
    fun `a quiet show asks once, a season done without a score asks while it's fresh`() {
        assertEquals(
            listOf("reminder_quiet"),
            kinds(facts(status = ShowStatus.ASKED, last = Ep(12, 1, 2), episodes = s1, seen = setOf(11, 12))),
        )
        assertEquals(emptyList(), kinds(facts(episodes = s1, rated = setOf(1))))
        assertEquals(emptyList(), kinds(facts(episodes = s1, daysAgo = 30)))
        assertEquals(emptyList(), kinds(facts(episodes = s1, seen = setOf(11, 13))))
        assertEquals(emptyList(), kinds(facts(episodes = s1, last = null)))
        assertEquals("season-done:7:1", SeriesNudgeRules.of(facts(episodes = s1), today, zone).single().key)
    }
}
