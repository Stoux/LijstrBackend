package nl.lijstr.social

import nl.lijstr.identity.Permission
import nl.lijstr.integrations.PlaybackSuggested
import nl.lijstr.opinions.series.SeriesNudges
import nl.lijstr.stats.YirSnapshotReady
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.test.assertEquals

class NudgeIntegrationTest : IntegrationTest() {
    @Autowired
    private lateinit var nudges: SeriesNudges

    @Autowired
    private lateinit var clock: Clock

    @Autowired
    private lateinit var events: ApplicationEventPublisher

    @Test
    fun `a ready year in review is told once, yours and your group's apart`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))

        events.publishEvent(YirSnapshotReady(me.id, null, 2026))
        events.publishEvent(YirSnapshotReady(me.id, null, 2026))
        events.publishEvent(YirSnapshotReady(null, groupId, 2026))

        val mine =
            loggedIn(me)
                .get("/api/v1/me/inbox?section=group")
                .body["items"]
                .values()
                .toList()
        val kims =
            loggedIn(kim)
                .get("/api/v1/me/inbox?section=group")
                .body["items"]
                .values()
                .toList()
        assertEquals(listOf(groupId, null), mine.map { it["ref"]["groupId"]?.takeIf { n -> n.isNumber }?.asLong() })
        assertEquals(listOf("yir_ready"), kims.map { it["kind"].asString() })
        assertEquals(2026, kims[0]["ref"]["year"].asInt())
    }

    @Test
    fun `a playback suggestion lands under Gezien with its episode`() {
        val me = fixtures.user()
        val show = fixtures.show("Afspeelserie", listOf(2))

        events.publishEvent(PlaybackSuggested(me.id, 41, show.id, listOf(show.ep(1, 2))))
        events.publishEvent(PlaybackSuggested(me.id, 41, show.id, listOf(show.ep(1, 2))))

        val items = loggedIn(me).get("/api/v1/me/inbox?section=playback").body["items"]
        assertEquals(1, items.size())
        assertEquals(41, items[0]["ref"]["suggestionId"].asInt())
        assertEquals(show.ep(1, 2), items[0]["episode"]["id"].asLong())
    }

    @Test
    fun `an episode out today and a season just done without a score are told once`() {
        val me = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val show = fixtures.show("Nudgeserie", listOf(2, 1), unaired = 1)
        val today = LocalDate.now(clock.withZone(ZoneId.of("Europe/Amsterdam")))
        db.execute("update episode set air_date = '$today' where id = ${show.ep(2, 1)}")
        val api = loggedIn(me)
        api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        api.post("/api/v1/episodes/${show.ep(1, 2)}/checkin")

        nudges.run(today)
        nudges.run(today)

        val items =
            api
                .get("/api/v1/me/inbox")
                .body["items"]
                .values()
                .toList()
        assertEquals(listOf("reminder_season", "new_episode"), items.map { it["kind"].asString() }, "$items")
        assertEquals(1, items[0]["ref"]["season"].asInt())
        assertEquals(show.ep(2, 1), items[1]["episode"]["id"].asLong())
        assertEquals("episodes", items[1]["section"].asString())
    }

    @Test
    fun `on Mondays five or more open titles in your groups means you're behind`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val films = (1..5).map { fixtures.movie("Open $it", 2020, 7.0, null, groupId) }
        val kimApi = loggedIn(kim)
        films.forEach { kimApi.post("/api/v1/titles/$it/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0))) }
        val monday = LocalDate.of(2026, 12, 7).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        nudges.run(monday.plusDays(1))
        val tuesday = loggedIn(me).get("/api/v1/me/inbox?section=reminders").body["items"].size()
        nudges.run(monday)
        nudges.run(monday)

        val items = loggedIn(me).get("/api/v1/me/inbox?section=reminders").body["items"]
        assertEquals(0, tuesday)
        assertEquals(1, items.size())
        assertEquals("behind", items[0]["kind"].asString())
        assertEquals(5, items[0]["ref"]["open"].asInt())
        assertEquals(0, loggedIn(kim).get("/api/v1/me/inbox?section=reminders").body["items"].size())
    }
}
