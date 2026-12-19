package nl.lijstr.stats

import nl.lijstr.identity.Permission
import nl.lijstr.integrations.PlaybackLogged
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.Tables.YIR_SNAPSHOT
import nl.lijstr.stats.service.StatsService
import nl.lijstr.stats.service.YirService
import nl.lijstr.stats.service.YirState
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RecordApplicationEvents
class StatsIntegrationTest : IntegrationTest() {
    @Autowired
    lateinit var recorded: ApplicationEvents

    @Autowired
    lateinit var stats: StatsService

    @Autowired
    lateinit var yir: YirService

    @Autowired
    lateinit var events: ApplicationEventPublisher

    private val today = LocalDate.now(java.time.ZoneId.of("Europe/Amsterdam"))

    private fun film(runtime: Int = 100): Long =
        db
            .insertInto(TITLE)
            .set(TITLE.KIND, "movie")
            .set(TITLE.TMDB_ID, tmdb.incrementAndGet())
            .set(TITLE.ORIGINAL_TITLE, "Statsfilm ${tmdb.get()}")
            .set(TITLE.RUNTIME_MIN, runtime)
            .set(TITLE.IMDB_RATING, BigDecimal("7.0"))
            .returning(TITLE.ID)
            .fetchSingle()
            .id!!

    private fun list(
        group: Long,
        vararg titles: Long,
    ) = titles.forEach {
        db
            .insertInto(GROUP_TITLE)
            .set(GROUP_TITLE.GROUP_ID, group)
            .set(GROUP_TITLE.TITLE_ID, it)
            .execute()
    }

    private fun rate(
        user: Fixtures.User,
        title: Long,
        score: String,
        at: LocalDate,
        review: String? = null,
    ) {
        db
            .insertInto(RATING)
            .set(RATING.USER_ID, user.id)
            .set(RATING.TITLE_ID, title)
            .set(RATING.SCORE, BigDecimal(score))
            .set(RATING.REVIEW, review)
            .set(RATING.CREATED_AT, at.atTime(12, 0).atOffset(ZoneOffset.UTC))
            .execute()
    }

    private fun watch(
        user: Fixtures.User,
        title: Long,
        at: LocalDate?,
    ) {
        db
            .insertInto(WATCH)
            .set(WATCH.USER_ID, user.id)
            .set(WATCH.TITLE_ID, title)
            .set(WATCH.WATCHED_AT, at?.atTime(20, 0)?.atOffset(ZoneOffset.UTC))
            .set(WATCH.PRECISION, if (at == null) "none" else "day")
            .set(WATCH.SOURCE, if (at == null) "import_lijstr" else "manual")
            .set(WATCH.WHERE_KIND, at?.let { "netflix" })
            .execute()
    }

    /** Three film fans in one group, each scoring three listed films this year and one in 2019. */
    private fun scene(): Triple<List<Fixtures.User>, String, List<Long>> {
        val people =
            listOf(
                "Anna Proef",
                "Bram Proef",
                "Cees Proef",
            ).map { fixtures.user(it, setOf(Permission.MOVIES)) }
        val (groupId, slug) = fixtures.group(false, true, false, *people.toTypedArray())
        val films = listOf(film(), film(120), film(90), film())
        list(groupId, *films.toLongArray())
        val recent = today.minusDays(3)
        listOf(listOf("9.0", "3.0", "7.0"), listOf("8.5", "9.5", "6.0"), listOf("8.0", "6.0", "7.5")).forEachIndexed {
            i,
            scores,
            ->
            scores.forEachIndexed { f, s ->
                rate(
                    people[i],
                    films[f],
                    s,
                    recent,
                    if (i == 0 &&
                        f == 0
                    ) {
                        "Mooi"
                    } else {
                        null
                    },
                )
            }
            rate(people[i], films[3], "6.${i + 1}", LocalDate.of(2019, 6, 1))
        }
        watch(people[0], films[0], recent)
        watch(people[0], films[1], recent.minusDays(1))
        watch(people[0], films[3], null)
        return Triple(people, slug, films)
    }

    @Test
    fun `personal stats follow the period and type`() {
        val (people, _, films) = scene()
        val me = loggedIn(people[0])
        val res = me.get("/api/v1/me/stats?period=year&type=movie")
        assertEquals(200, res.status, res.toString())
        val kpis = res.body["stats"]["kpis"]
        assertEquals(2, kpis["films"].asInt())
        assertEquals(220, kpis["minutes"].asInt())
        assertEquals(3, kpis["scored"].asInt())
        assertEquals(6.3, kpis["avg"].asDouble())
        assertEquals("year", res.body["stats"]["period"].asString())
        assertEquals("netflix", res.body["stats"]["where"][0]["kind"].asString())
        assertTrue(res.body["titles"].has(films[0].toString()))
        assertEquals(2, res.body["stats"]["compare"].size())

        val all = me.get("/api/v1/me/stats?period=all").body["stats"]["kpis"]
        assertEquals(3, all["films"].asInt())
        assertEquals(220, all["minutes"].asInt())
        assertEquals(4, all["scored"].asInt())
    }

    @Test
    fun `a public group's stats are public, over its public profiles only`() {
        val (people, slug, _) = scene()
        val url = "/api/v1/groups/$slug/stats?period=year"
        assertEquals(404, client().init().get(url).status)
        db.execute("update user_group set public = true where slug = '$slug'")
        db.execute("update app_user set profile_public = true where id = ${people[0].id}")

        val visitor = client().init().get(url)
        val outsider = loggedIn(fixtures.user("Buiten Staander")).get(url)
        val member = loggedIn(people[1]).get(url)

        listOf(visitor, outsider).forEach {
            assertEquals(200, it.status, it.toString())
            assertEquals(listOf(people[0].id), it.body["stats"]["members"].values().map { m -> m["userId"].asLong() })
            assertEquals(1, it.body["users"].size())
            // One visible person isn't enough to call a film divisive.
            assertEquals(0, it.body["stats"]["divisive"].size())
        }
        assertEquals(3, member.body["stats"]["members"].size())
        assertEquals(401, client().init().get("/api/v1/me/stats").status)
    }

    @Test
    fun `a private group's stats are for members only`() {
        val (people, slug, films) = scene()
        val res = loggedIn(people[1]).get("/api/v1/groups/$slug/stats?period=year")
        assertEquals(200, res.status, res.toString())
        val s = res.body["stats"]
        assertEquals(3, s["members"].size())
        assertEquals(films[1], s["divisive"][0]["titleId"].asLong())
        assertEquals(films[0], s["consensus"][0]["titleId"].asLong())
        assertEquals(3, res.body["users"].size())
        assertEquals(404, loggedIn(fixtures.user("Buiten Staander")).get("/api/v1/groups/$slug/stats").status)
    }

    @Test
    fun `cached stats drop on a change`() {
        val (people, _, films) = scene()
        assertEquals(
            3,
            stats
                .personal(
                    people[0].id,
                    nl.lijstr.stats.calculation.Period.YEAR,
                    nl.lijstr.stats.calculation.StatsType.ALL,
                ).stats.kpis.scored,
        )
        rate(people[0], film(), "5.0", today.minusDays(1))
        // Still cached until an event says otherwise.
        assertEquals(
            3,
            stats
                .personal(
                    people[0].id,
                    nl.lijstr.stats.calculation.Period.YEAR,
                    nl.lijstr.stats.calculation.StatsType.ALL,
                ).stats.kpis.scored,
        )
        events.publishEvent(OpinionChanged(people[0].id, films[3]))
        assertEquals(
            4,
            stats
                .personal(
                    people[0].id,
                    nl.lijstr.stats.calculation.Period.YEAR,
                    nl.lijstr.stats.calculation.StatsType.ALL,
                ).stats.kpis.scored,
        )
        events.publishEvent(PlaybackLogged(people[0].id, films[3]))
    }

    @Test
    fun `year in review, live or locked this year, frozen for past years`() {
        val (people, slug, films) = scene()
        val me = loggedIn(people[0])
        val years =
            me
                .get("/api/v1/me/yir")
                .body
                .values()
                .map { it["year"].asInt() to it["state"].asString() }
        assertEquals(today.year, years.first().first)
        assertTrue(2019 to "frozen" in years)

        val now = me.get("/api/v1/me/yir/${today.year}?group=$slug")
        assertEquals(200, now.status, now.toString())
        if (now.body["state"].asString() == "locked") {
            assertTrue(now.body["me"].isNull)
            assertEquals(2, now.body["soFar"]["films"].asInt())
        } else {
            assertEquals(films[0], now.body["me"]["number1"]["titleId"].asLong())
            assertEquals(1, now.body["me"]["totals"]["reviews"].asInt())
            assertEquals(2, now.body["group"]["cards"]["totals"]["titles"].asInt())
        }

        val old = me.get("/api/v1/me/yir/2019?group=$slug")
        assertEquals("frozen", old.body["state"].asString())
        assertTrue(old.body["oldLijstr"].asBoolean())
        assertTrue(old.body["me"]["totals"].path("minutes").let { it.isNull || it.isMissingNode })
        assertEquals(1, old.body["me"]["totals"]["films"].asInt())
        assertEquals(1, old.body["group"]["cards"]["totals"]["titles"].asInt())
        val stored = db.fetchCount(YIR_SNAPSHOT, YIR_SNAPSHOT.USER_ID.eq(people[0].id).and(YIR_SNAPSHOT.YEAR.eq(2019)))
        assertEquals(1, stored)
        // Reopened unchanged, even after new data for that year.
        rate(people[0], film(), "1.0", LocalDate.of(2019, 7, 1))
        events.publishEvent(OpinionChanged(people[0].id, films[0]))
        assertEquals(old.body["me"].toString(), me.get("/api/v1/me/yir/2019").body["me"].toString())

        assertEquals(404, me.get("/api/v1/me/yir/${today.year + 1}").status)
        assertEquals(404, me.get("/api/v1/me/yir/2019?group=nope").status)
    }

    @Test
    fun `the nightly job writes December cards and freezes them on 1 January`() {
        val (people, _, _) = scene()
        val year = today.year
        assertEquals("not December", yir.nightly(LocalDate.of(year, 6, 1))["skipped"])
        val december = yir.nightly(LocalDate.of(year, 12, 5))
        assertEquals(false, december["frozen"])
        assertTrue((december["people"] as Int) >= 3)
        // "Je jaar staat klaar" once: the first December snapshot, not the re-runs or the freeze.
        val ready = { recorded.stream(YirSnapshotReady::class.java).filter { it.userId == people[0].id }.count() }
        assertEquals(1, ready())
        assertTrue(recorded.stream(YirSnapshotReady::class.java).anyMatch { it.groupId != null && it.year == year })
        yir.nightly(LocalDate.of(year, 12, 6))
        assertEquals(1, ready())
        val row =
            db
                .selectFrom(
                    YIR_SNAPSHOT,
                ).where(YIR_SNAPSHOT.USER_ID.eq(people[0].id), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
                .fetchSingle()
        assertFalse(row.frozen!!)
        yir.nightly(LocalDate.of(year + 1, 1, 1))
        assertEquals(1, ready())
        assertTrue(
            db
                .selectFrom(
                    YIR_SNAPSHOT,
                ).where(YIR_SNAPSHOT.USER_ID.eq(people[0].id), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
                .fetchSingle()
                .frozen!!,
        )
        assertEquals(YirState.LIVE, yir.state(year, LocalDate.of(year, 12, 1)))
        assertEquals(YirState.LOCKED, yir.state(year, LocalDate.of(year, 11, 30)))
        assertEquals(YirState.FROZEN, yir.state(year - 1, LocalDate.of(year, 1, 1)))
        assertNull(yir.state(year + 1, LocalDate.of(year, 1, 1)))
        assertTrue(row.generatedAt!!.isBefore(OffsetDateTime.now().plusMinutes(1)))
    }

    private companion object {
        val tmdb = AtomicInteger((System.nanoTime() % 1_000_000).toInt() + 80_000_000)
    }
}
