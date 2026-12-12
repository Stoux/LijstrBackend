package nl.lijstr.stats.calculation

import nl.lijstr.stats.calculation.StatsFixtures.TODAY
import nl.lijstr.stats.calculation.StatsFixtures.episode
import nl.lijstr.stats.calculation.StatsFixtures.score
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class GroupStatsCalcTest {
    private val scores =
        listOf(
            // Title 1: split. Title 2: everyone loves it. Title 3: only two scores. Title 9: not listed.
            score(1, 3.0, "2026-02-01", user = 1),
            score(1, 9.5, "2026-02-01", user = 2),
            score(1, 6.0, "2026-02-01", user = 3),
            score(2, 8.0, "2026-02-01", user = 1),
            score(2, 8.2, "2026-02-01", user = 2),
            score(2, 8.0, "2026-02-01", user = 3),
            score(3, 5.0, "2026-02-01", user = 1),
            score(3, 5.0, "2026-02-01", user = 2),
            score(9, 1.0, "2026-02-01", user = 1),
            score(9, 1.0, "2026-02-01", user = 2),
            score(9, 1.0, "2026-02-01", user = 3),
            // Someone outside the shared members.
            score(2, 1.0, "2026-02-01", user = 99),
        )

    private val facts =
        GroupFacts(
            memberIds = listOf(1, 2, 3),
            scores = scores,
            watches =
                listOf(
                    episode(5, 1, "2026-01-01", user = 2),
                    episode(5, 2, "2026-01-02", user = 2),
                    episode(5, 1, null, user = 3),
                ),
            listed = setOf(1, 2, 3),
            imdb = mapOf(1L to 7.0, 2L to 8.6),
            match = { a, b -> if (a + b == 3L) 80 else null },
        )

    @Test
    fun `group blocks over listed titles and shared members`() {
        val g = GroupStatsCalc.compute(facts, Period.YEAR, StatsType.ALL, TODAY)
        assertEquals(listOf(MemberScore(1, 5.3, 3), MemberScore(3, 7.0, 2), MemberScore(2, 7.6, 3)), g.members)
        assertEquals(listOf(listOf(null, 80, null), listOf(80, null, null), listOf(null, null, null)), g.overlap.pct)
        assertEquals(listOf(Watcher(2, 2), Watcher(1, 0), Watcher(3, 0)), g.watchers)
        assertEquals(listOf(1L, 2L), g.divisive.map { it.titleId })
        assertEquals(3.0 to 9.5, g.divisive.first().let { it.min to it.max })
        assertEquals(listOf(Consensus(2, 8.1, 0.2, 3)), g.consensus)
        assertEquals(listOf(GroupImdb(1, 6.2, 7.0, -0.8), GroupImdb(2, 8.1, 8.6, -0.5)), g.vsImdb)
    }

    @Test
    fun `period and type filter, and IMDb keeps both ends`() {
        assertEquals(emptyList(), GroupStatsCalc.compute(facts, Period.YEAR, StatsType.SHOW, TODAY).divisive)
        assertEquals(
            1,
            GroupStatsCalc
                .compute(facts, Period.ALL, StatsType.ALL, TODAY)
                .watchers
                .first {
                    it.userId == 3L
                }.episodes,
        )
        val many =
            (1L..30L).associateWith {
                listOf(
                    score(it, 5.0 + it / 10.0, "2026-01-01", 1),
                    score(it, 5.0, "2026-01-01", 2),
                    score(it, 5.0, "2026-01-01", 3),
                )
            }
        val list = GroupStatsCalc.vsImdb(many, (1L..30L).associateWith { 5.0 })
        assertEquals(20, list.size)
        assertEquals(listOf(1L, 30L), listOf(list.first().titleId, list.last().titleId))
    }
}
