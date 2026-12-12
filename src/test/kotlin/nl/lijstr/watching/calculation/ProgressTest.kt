package nl.lijstr.watching.calculation

import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProgressTest {
    private val today = LocalDate.of(2026, 12, 12)
    private val recent = OffsetDateTime.of(2026, 12, 1, 20, 0, 0, 0, ZoneOffset.UTC)
    private val longAgo = OffsetDateTime.of(2026, 1, 1, 20, 0, 0, 0, ZoneOffset.UTC)

    /** Specials (1 ep), S1 (4 eps), S2 (4 eps, last two not aired yet). Ids: season × 100 + number. */
    private val show =
        ShowFacts(
            episodes =
                listOf(EpisodeRef(1, 0, 1, LocalDate.of(2020, 1, 1))) +
                    (1..4).map { EpisodeRef(100L + it, 1, it, LocalDate.of(2021, 1, it)) } +
                    (1..4).map {
                        EpisodeRef(
                            200L + it,
                            2,
                            it,
                            if (it <=
                                2
                            ) {
                                LocalDate.of(2022, 1, it)
                            } else {
                                LocalDate.of(2027, 1, it)
                            },
                        )
                    },
            running = true,
        )

    private fun of(
        viewing: Viewing,
        facts: ShowFacts = show,
    ) = Progresses.of(facts, viewing, today)

    @Test
    fun `in order, last seen episode and next`() {
        val p = of(Viewing(setOf(101, 102, 103), lastAt = recent))

        assertEquals("S1E3", p.text)
        assertEquals(50, p.pct)
        assertEquals(Tier.PCT, p.tier)
        assertEquals(ShowStatus.WATCHING, p.status)
        assertEquals(Ep(104, 1, 4), p.next)
        assertEquals(Ep(103, 1, 3), p.last)
        assertEquals(6, p.aired)
    }

    @Test
    fun `gaps and anthologies show a percentage`() {
        assertEquals("33%", of(Viewing(setOf(101, 103))).text)
        assertEquals("17%", of(Viewing(setOf(101)), show.copy(anthology = true)).text)
    }

    @Test
    fun `everything aired seen on a running show keeps watching, ended finishes`() {
        val all = Viewing(setOf(101, 102, 103, 104, 201, 202), lastAt = longAgo)

        assertEquals("✓", of(all).text)
        assertEquals(Tier.DONE, of(all).tier)
        assertEquals(ShowStatus.WATCHING, of(all).status)
        assertNull(of(all).next)
        assertEquals(ShowStatus.FINISHED, of(all, show.copy(running = false)).status)
    }

    @Test
    fun `quiet and behind asks, your own status always wins`() {
        assertEquals(ShowStatus.ASKED, of(Viewing(setOf(101), lastAt = longAgo)).status)
        assertEquals(ShowStatus.ASKED, of(Viewing(setOf(101))).status)
        val stopped = of(Viewing(setOf(101), statusSet = ShowStatus.STOPPED, lastAt = recent))
        assertEquals(ShowStatus.STOPPED, stopped.status)
        assertEquals(true, stopped.statusSet)
        assertNull(stopped.next)
    }

    @Test
    fun `season states cover episodes, vague ones mark the text`() {
        val upto =
            of(
                Viewing(
                    emptySet(),
                    listOf(SeasonState(1, SeasonStateKind.ALL), SeasonState(2, SeasonStateKind.UPTO, 1)),
                    lastAt = recent,
                ),
            )
        assertEquals("S2E1", upto.text)

        val some = of(Viewing(setOf(201), listOf(SeasonState(1, SeasonStateKind.SOME)), lastAt = recent))
        assertEquals("~S2E1", some.text)
        assertEquals(Ep(202, 2, 2), some.next)

        val unsure = of(Viewing(setOf(101), listOf(SeasonState(2, SeasonStateKind.UNSURE)), lastAt = recent))
        assertEquals("S1E1 + ?", unsure.text)
    }

    @Test
    fun `only vague data`() {
        val someOnly = of(Viewing(emptySet(), listOf(SeasonState(1, SeasonStateKind.SOME))))
        assertEquals("losse afl.", someOnly.text)
        assertEquals(Tier.PARTIAL, someOnly.tier)
        assertNull(someOnly.status)
        assertEquals("?", of(Viewing(emptySet(), listOf(SeasonState(1, SeasonStateKind.UNSURE)))).text)
        assertEquals(
            "losse afl. + ?",
            of(
                Viewing(
                    emptySet(),
                    listOf(SeasonState(1, SeasonStateKind.SOME), SeasonState(2, SeasonStateKind.UNSURE)),
                ),
            ).text,
        )
    }

    @Test
    fun `nothing seen, small start, specials only when included`() {
        val none = of(Viewing(emptySet()))
        assertNull(none.text)
        assertEquals(Tier.NONE, none.tier)
        assertNull(none.status)

        val big = ShowFacts((1..20).map { EpisodeRef(it.toLong(), 1, it, LocalDate.of(2020, 1, it)) }, running = false)
        assertEquals(Tier.STARTED, of(Viewing(setOf(1, 2)), big).tier)

        val withSpecials = of(Viewing(setOf(1, 101), includeSpecials = true, lastAt = recent))
        assertEquals(7, withSpecials.aired)
        assertEquals("S1E1", withSpecials.text)
    }

    @Test
    fun `season shares and codes`() {
        val shares = Progresses.seasonPct(show, Viewing(setOf(1, 101, 102)), today)

        assertEquals(mapOf(0 to 100, 1 to 50, 2 to 0), shares)
        assertEquals(SeasonStateKind.UPTO, SeasonStateKind.of("upto"))
        assertEquals(ShowStatus.ARCHIVED, ShowStatus.of("archived"))
        assertNull(ShowStatus.of(null))
    }
}
