package nl.lijstr.movienight

import nl.lijstr.identity.Permission
import nl.lijstr.movienight.session.NightStore
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_MEMBER
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_VOTE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.SEEN_SUGGESTION
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.Tables.WATCH_WITH
import nl.lijstr.support.ApiClient
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletResponse
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MovieNightIntegrationTest : IntegrationTest() {
    @Autowired
    lateinit var store: NightStore

    private fun film(runtime: Int = 100): Long =
        db
            .insertInto(TITLE)
            .set(TITLE.KIND, "movie")
            .set(TITLE.TMDB_ID, tmdb.incrementAndGet())
            .set(TITLE.ORIGINAL_TITLE, "Avondfilm ${tmdb.get()}")
            .set(TITLE.RUNTIME_MIN, runtime)
            .set(TITLE.IMDB_RATING, BigDecimal("7.2"))
            .returning(TITLE.ID)
            .fetchSingle()
            .id!!

    private fun wants(
        user: Fixtures.User,
        title: Long,
    ) {
        db
            .insertInto(TITLE_STATE)
            .set(TITLE_STATE.USER_ID, user.id)
            .set(TITLE_STATE.TITLE_ID, title)
            .set(TITLE_STATE.WANT_TO_SEE, true)
            .execute()
    }

    private fun scored(
        user: Fixtures.User,
        title: Long,
    ) {
        db
            .insertInto(RATING)
            .set(RATING.USER_ID, user.id)
            .set(RATING.TITLE_ID, title)
            .set(RATING.SCORE, BigDecimal("8.0"))
            .execute()
    }

    private data class Scene(
        val host: Fixtures.User,
        val friend: Fixtures.User,
        val films: List<Long>,
    )

    /** Two friends in a group with four listed films: the friend wants #2, the host saw #1. */
    private fun scene(): Scene {
        val host = fixtures.user("Hanna Host", setOf(Permission.MOVIES))
        val friend = fixtures.user("Frits Vriend", setOf(Permission.MOVIES))
        val (groupId, _) = fixtures.group(false, true, false, host, friend)
        val films = listOf(film(), film(), film(150), film())
        films.forEach {
            db
                .insertInto(
                    GROUP_TITLE,
                ).set(GROUP_TITLE.GROUP_ID, groupId)
                .set(GROUP_TITLE.TITLE_ID, it)
                .execute()
        }
        scored(host, films[0])
        wants(friend, films[1])
        return Scene(host, friend, films)
    }

    private fun events(stream: MockHttpServletResponse) =
        stream.contentAsString.lines().count { it.startsWith("event:night") }

    private class Party(
        val h: ApiClient,
        val f: ApiClient,
        val g: ApiClient,
        val code: String,
        val guestId: Long,
        val hostStream: MockHttpServletResponse,
        val guestStream: MockHttpServletResponse,
    )

    @Test
    fun `two friends and a guest reach a match and log it together`() {
        val scene = scene()
        val party = lobby(scene)
        swipe(party, scene.films)
        pickAndLog(party, scene)
    }

    private fun lobby(scene: Scene): Party {
        val (host, friend, _) = scene
        val h = loggedIn(host)
        val created = h.post("/api/v1/movie-nights", mapOf<String, Any>())
        assertEquals(201, created.status, created.toString())
        val code = created.body["code"].asString()
        assertEquals("lobby", created.body["status"].asString())

        val f = loggedIn(friend)
        assertEquals(2, f.post("/api/v1/movie-nights/${code.lowercase()}/join").body["members"].size())
        val g = client()
        val joined = g.post("/api/v1/movie-nights/$code/guests", mapOf("name" to "Gast Kim"))
        assertEquals(201, joined.status, joined.toString())
        g.headers["X-Guest-Token"] = joined.body["token"].asString()
        val guestId = joined.body["night"]["me"].asLong()

        val hostStream = h.stream("/api/v1/movie-nights/$code/stream")
        val guestStream = client().stream("/api/v1/movie-nights/$code/stream?guest=${joined.body["token"].asString()}")
        assertTrue(events(hostStream) >= 1)
        assertTrue(g.get("/api/v1/movie-nights/$code").body["members"].any { it["online"].asBoolean() })

        // Strictest wins: nobody may have seen it, and not too long.
        h.put("/api/v1/movie-nights/$code/answers", mapOf("seen" to "new"))
        g.put("/api/v1/movie-nights/$code/answers", mapOf("length" to "normal", "genres" to emptyList<Int>()))
        assertEquals(403, f.post("/api/v1/movie-nights/$code/start").status)
        assertEquals("questions", h.post("/api/v1/movie-nights/$code/questions").body["status"].asString())
        val started = h.post("/api/v1/movie-nights/$code/start")
        assertEquals("swiping", started.body["status"].asString(), started.toString())
        assertEquals("new", started.body["combined"]["seen"].asString())
        assertEquals("normal", started.body["combined"]["length"].asString())
        return Party(h, f, g, code, guestId, hostStream, guestStream)
    }

    private fun swipe(
        party: Party,
        films: List<Long>,
    ) = with(party) {
        val deck = g.get("/api/v1/movie-nights/$code/deck")
        assertEquals(200, deck.status, deck.toString())
        val dealt = deck.body["cards"].values().map { it["titleId"].asLong() }
        // Wanted first, then the list; the long one only after quietly widening. The one the host
        // saw never comes (hard rule), and without TMDB here that's the end.
        assertEquals(listOf(films[1], films[3], films[2]), dealt)
        assertFalse(deck.body["more"].asBoolean())
        assertEquals("Avondfilm", deck.body["titles"][films[1].toString()]["title"].asString().substringBefore(' '))
        assertNull(deck.body["titles"][films[1].toString()]["expected"])

        assertFalse(
            h.put("/api/v1/movie-nights/$code/votes/${films[1]}", mapOf("yes" to true)).body["match"].asBoolean(),
        )
        assertFalse(
            f.put("/api/v1/movie-nights/$code/votes/${films[1]}", mapOf("yes" to true)).body["match"].asBoolean(),
        )
        g.put("/api/v1/movie-nights/$code/votes/${films[3]}", mapOf("yes" to false))
        assertEquals(404, g.put("/api/v1/movie-nights/$code/votes/${films[0]}", mapOf("yes" to true)).status)
        // Votes stay hidden while swiping; progress shows.
        val mid = f.get("/api/v1/movie-nights/$code").body
        assertTrue(mid["votes"].isNull)
        assertEquals(1, mid["members"].first { it["id"].asLong() == guestId }["swiped"].asInt())
        val last = g.put("/api/v1/movie-nights/$code/votes/${films[1]}", mapOf("yes" to true))
        assertTrue(last.body["match"].asBoolean(), last.toString())
        assertEquals(
            listOf(films[1]),
            g
                .get("/api/v1/movie-nights/$code")
                .body["matches"]
                .values()
                .map { it.asLong() },
        )
        assertTrue(events(guestStream) >= 5, guestStream.contentAsString.take(200))
        assertTrue(hostStream.contentAsString.contains("\"matches\":[${films[1]}]"))
    }

    private fun pickAndLog(
        party: Party,
        scene: Scene,
    ) = with(party) {
        val (host, friend, films) = scene
        val picked = h.post("/api/v1/movie-nights/$code/pick", mapOf("titleId" to films[1]))
        assertEquals("done", picked.body["status"].asString())
        assertEquals(3, g.get("/api/v1/movie-nights/$code").body["votes"][0]["yes"].size())
        assertEquals(404, g.post("/api/v1/movie-nights/$code/guests", mapOf("name" to "Te Laat")).status)

        // Samen gezien: the friend logs it, the host gets "Frits denkt dat je 'm zag". Guests can't.
        assertEquals(401, g.post("/api/v1/movie-nights/$code/log").status)
        assertEquals(204, f.post("/api/v1/movie-nights/$code/log", mapOf("where" to "thuis")).status)
        assertEquals(409, h.post("/api/v1/movie-nights/$code/log").status)
        val watch = db.selectFrom(WATCH).where(WATCH.USER_ID.eq(friend.id), WATCH.TITLE_ID.eq(films[1])).fetchSingle()
        assertEquals(
            listOf(
                host.id,
            ),
            db.select(WATCH_WITH.USER_ID).from(WATCH_WITH).where(WATCH_WITH.WATCH_ID.eq(watch.id)).fetch().map {
                it.value1()
            },
        )
        assertTrue(
            db.fetchExists(
                SEEN_SUGGESTION,
                SEEN_SUGGESTION.USER_ID.eq(host.id),
                SEEN_SUGGESTION.TITLE_ID.eq(films[1]),
                SEEN_SUGGESTION.REASON.eq("movie_night"),
            ),
        )
        val state =
            db
                .selectFrom(
                    TITLE_STATE,
                ).where(TITLE_STATE.USER_ID.eq(friend.id), TITLE_STATE.TITLE_ID.eq(films[1]))
                .fetchSingle()
        assertEquals("yes" to false, state.answer to state.wantToSee)
        assertTrue(h.get("/api/v1/movie-nights/$code").body["logged"].asBoolean())
    }

    @Test
    fun `strangers get a 404, guests need their own token`() {
        val (host, _, _) = scene()
        val h = loggedIn(host)
        val code = h.post("/api/v1/movie-nights").body["code"].asString()
        assertEquals(404, loggedIn(fixtures.user("Onbekende Ander")).get("/api/v1/movie-nights/$code").status)
        val anon = client()
        assertEquals(404, anon.get("/api/v1/movie-nights/$code").status)
        anon.headers["X-Guest-Token"] = "1-2.forged"
        assertEquals(404, anon.get("/api/v1/movie-nights/$code").status)
        assertEquals(400, anon.post("/api/v1/movie-nights/$code/guests", mapOf("name" to " ")).status)
        assertEquals(404, anon.post("/api/v1/movie-nights/NOPE-00/guests", mapOf("name" to "Kim")).status)
        val other = h.post("/api/v1/movie-nights").body["code"].asString()
        val token = anon.post("/api/v1/movie-nights/$other/guests", mapOf("name" to "Kim")).body["token"].asString()
        anon.headers["X-Guest-Token"] = token
        assertEquals(200, anon.get("/api/v1/movie-nights/$other").status)
        assertEquals(404, anon.get("/api/v1/movie-nights/$code").status)
        assertEquals(204, anon.post("/api/v1/movie-nights/$other/leave").status)
        assertEquals(404, anon.get("/api/v1/movie-nights/$other").status)
        assertEquals(404, h.post("/api/v1/movie-nights", mapOf("groupId" to Long.MAX_VALUE)).status)
        assertEquals("done", h.post("/api/v1/movie-nights/$other/end").body["status"].asString())
        assertEquals(409, h.post("/api/v1/movie-nights/$other/start").status)
    }

    @Test
    fun `closed and unknown codes look the same, and guessing is limited per IP`() {
        val (host, _, _) = scene()
        val h = loggedIn(host)
        val open = h.post("/api/v1/movie-nights").body["code"].asString()
        val closed = h.post("/api/v1/movie-nights").body["code"].asString()
        h.post("/api/v1/movie-nights/$closed/end")
        val guest = mapOf("name" to "Kim")
        val unknown = client("203.0.113.10").post("/api/v1/movie-nights/NOPE-NOPE-NOPE-000/guests", guest)
        val done = client("203.0.113.11").post("/api/v1/movie-nights/$closed/guests", guest)
        assertEquals(unknown.status to unknown.body["errorCode"], done.status to done.body["errorCode"])
        assertEquals(404, done.status)

        val prober = client("203.0.113.12")
        repeat(20) { assertEquals(404, prober.get("/api/v1/movie-nights/KAAS-KAAS-KAAS-$it").status) }
        assertEquals(429, prober.get("/api/v1/movie-nights/$open").status)
        assertEquals(429, prober.post("/api/v1/movie-nights/$open/guests", guest).status)

        val joiner = client("203.0.113.13")
        repeat(
            10,
        ) { assertEquals(201, joiner.post("/api/v1/movie-nights/$open/guests", mapOf("name" to "Gast $it")).status) }
        assertEquals(429, joiner.post("/api/v1/movie-nights/$open/guests", guest).status)
    }

    @Test
    fun `at most 12 guests, and a guest token stops a day after the night`() {
        val (host, _, _) = scene()
        val h = loggedIn(host)
        val code = h.post("/api/v1/movie-nights").body["code"].asString()
        val guests =
            List(12) { i ->
                client("198.51.100.${i + 1}").also {
                    val joined = it.post("/api/v1/movie-nights/$code/guests", mapOf("name" to "Gast $i"))
                    assertEquals(201, joined.status)
                    it.headers["X-Guest-Token"] = joined.body["token"].asString()
                }
            }
        val late = client("198.51.100.99").post("/api/v1/movie-nights/$code/guests", mapOf("name" to "Gast 13"))
        assertEquals(409 to "movie_night_full", late.status to late.body["errorCode"].asString())

        h.post("/api/v1/movie-nights/$code/end")
        assertEquals(200, guests[0].get("/api/v1/movie-nights/$code").status)
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.ENDED_AT, OffsetDateTime.now().minusDays(2))
            .where(MOVIE_NIGHT.CODE.eq(code))
            .execute()
        assertEquals(404, guests[0].get("/api/v1/movie-nights/$code").status)
        assertEquals(200, h.get("/api/v1/movie-nights/$code").status)
    }

    @Test
    fun `votes and guests go after a week, the night and its pick stay`() {
        val (host, _, films) = scene()
        val h = loggedIn(host)
        val code = h.post("/api/v1/movie-nights").body["code"].asString()
        val g = client()
        g.headers["X-Guest-Token"] =
            g.post("/api/v1/movie-nights/$code/guests", mapOf("name" to "Kim")).body["token"].asString()
        h.post("/api/v1/movie-nights/$code/start")
        h.put("/api/v1/movie-nights/$code/votes/${films[1]}", mapOf("yes" to true))
        g.put("/api/v1/movie-nights/$code/votes/${films[1]}", mapOf("yes" to true))
        h.post("/api/v1/movie-nights/$code/pick", mapOf("titleId" to films[1]))
        val night = db.selectFrom(MOVIE_NIGHT).where(MOVIE_NIGHT.CODE.eq(code)).fetchSingle()
        db
            .update(
                MOVIE_NIGHT,
            ).set(MOVIE_NIGHT.CREATED_AT, OffsetDateTime.now().minusDays(8))
            .where(MOVIE_NIGHT.ID.eq(night.id))
            .execute()

        val purged = store.purge(OffsetDateTime.now().minusDays(7))
        assertTrue(purged.getValue("votes") >= 2)
        assertEquals(0, db.fetchCount(MOVIE_NIGHT_VOTE, MOVIE_NIGHT_VOTE.NIGHT_ID.eq(night.id)))
        assertEquals(1, db.fetchCount(MOVIE_NIGHT_MEMBER, MOVIE_NIGHT_MEMBER.NIGHT_ID.eq(night.id)))
        assertEquals(films[1], store.byId(night.id!!).chosenTitleId)
        assertEquals(films[1], h.get("/api/v1/movie-nights/$code").body["chosenTitleId"].asLong())
    }

    @Test
    fun `samen kijken shows what the people picked want and none of them saw`() {
        val (host, friend, films) = scene()
        wants(host, films[1])
        wants(host, films[0])
        wants(host, films[3])
        val res = loggedIn(host).get("/api/v1/together?users=${friend.id}")
        assertEquals(200, res.status, res.toString())
        assertEquals(listOf(host.id, friend.id), res.body["users"].values().map { it["id"].asLong() })
        // #1: host saw it (scored) so out; #2 both want; #4 only the host.
        assertEquals(
            listOf(films[1] to 3, films[3] to 1),
            res.body["titles"].values().map {
                it["titleId"].asLong() to
                    it["mask"].asInt()
            },
        )
        assertEquals(1, res.body["counts"]["3"].asInt())
        assertNotNull(res.body["cards"][films[3].toString()])
        assertEquals(404, loggedIn(host).get("/api/v1/together?users=${fixtures.user("Buiten Groep").id}").status)
    }

    private companion object {
        val tmdb = AtomicInteger((System.nanoTime() % 1_000_000).toInt() + 90_000_000)
    }
}
