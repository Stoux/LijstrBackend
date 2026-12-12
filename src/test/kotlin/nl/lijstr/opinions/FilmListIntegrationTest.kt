package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.integrations.PlaybackLogged
import nl.lijstr.support.ApiClient
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilmListIntegrationTest : IntegrationTest() {
    @Autowired
    private lateinit var events: ApplicationEventPublisher

    @Test
    fun `members get the whole list in one call with everyone's answers`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("La Haine", 1995, 8.1, "Haat", groupId)
        val other = fixtures.movie("Druk", 2020, 7.7, null, groupId)
        val off = fixtures.movie("Niet op de lijst")
        val kimApi = loggedIn(kim)
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.5, "review" to "Sterk"),
            ),
        )
        kimApi.put("/api/v1/titles/$other/state", mapOf("w" to true))
        kimApi.post("/api/v1/titles/$off/log", mapOf("mode" to "new", "rating" to mapOf("s" to 3.0)))
        loggedIn(me).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.5)))

        val list = loggedIn(me).get("/api/v1/groups/$slug/films")

        assertEquals(200, list.status, "$list")
        assertEquals(
            setOf(me.id, kim.id),
            list.body["members"]
                .values()
                .map { it["id"].asLong() }
                .toSet(),
        )
        val rows = list.body["rows"].values().associateBy { it["id"].asLong() }
        assertEquals(setOf(film, other), rows.keys)
        val haine = rows.getValue(film)
        assertEquals("La Haine", haine["title"].asString())
        assertEquals("Haat", haine["subtitle"].asString())
        assertEquals(8.0, haine["groupAvg"].asDouble())
        assertEquals(2, haine["groupN"].asInt())
        val kimOp = haine["ops"].values().first { it["u"].asLong() == kim.id }
        assertEquals("yes", kimOp["a"].asString())
        assertEquals(8.5, kimOp["s"].asDouble())
        assertEquals(true, kimOp["r"].asBoolean())
        assertTrue(kimOp.has("d"))
        val wish = rows.getValue(other)["ops"][0]
        assertEquals("none", wish["a"].asString())
        assertEquals(true, wish["w"].asBoolean())
        assertNull(wish.get("s"))
    }

    @Test
    fun `the ETag holds until something on the list changes`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        val api = loggedIn(me)

        val first = api.get("/api/v1/groups/$slug/films")
        val etag = first.raw.getHeader("ETag")!!
        val same = conditional(api, "/api/v1/groups/$slug/films", etag)
        api.put("/api/v1/titles/$film/state", mapOf("a" to "yes"))
        val changed = conditional(api, "/api/v1/groups/$slug/films", etag)

        assertEquals(304, same)
        assertEquals(200, changed)
    }

    @Test
    fun `deactivated people leave the list and member list, their rating stays on the title page`() {
        val me = fixtures.user()
        val gone = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, gone))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(gone).put("/api/v1/titles/$film/state", mapOf("a" to "yes"))
        db.execute("update app_user set deactivated_at = now() where id = ${gone.id}")
        val api = loggedIn(me)

        val group = api.get("/api/v1/groups/$slug")
        val list = api.get("/api/v1/groups/$slug/films")
        val page = api.get("/api/v1/titles/$film?group=$slug")

        assertEquals(listOf(me.id), group.body["members"].values().map { it["id"].asLong() })
        assertEquals(listOf(me.id), list.body["members"].values().map { it["id"].asLong() })
        assertTrue(list.body["rows"][0]["ops"].values().none { it["u"].asLong() == gone.id })
        assertEquals(listOf(gone.id), page.body["people"].values().map { it["user"]["id"].asLong() })
    }

    @Test
    fun `head gives the most recently active rows without an ETag, cold and from the cache`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val films = (1..4).map { fixtures.movie("Film $it", 2020, 7.0, null, groupId) }
        fixtures.show("Serie op de lijst", listOf(1), 0, 0, "ended", groupId)
        films.forEachIndexed { i, id ->
            db.execute(
                "update group_title set added_at = now() - interval '${i + 5} day' " +
                    "where title_id = $id and group_id = $groupId",
            )
        }
        val api = loggedIn(me)
        api.post("/api/v1/titles/${films[3]}/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0)))
        api.post("/api/v1/titles/${films[2]}/comments", mapOf("bodyMd" to "Nog iemand?"))

        val cold = api.get("/api/v1/groups/$slug/films?head=2")
        val full = api.get("/api/v1/groups/$slug/films")
        val cached = api.get("/api/v1/groups/$slug/films?head=2")

        // Same day: the more recently added first.
        listOf(cold, cached).forEach {
            assertEquals(listOf(films[2], films[3]), it.body["rows"].values().map { row -> row["id"].asLong() })
            assertNull(it.raw.getHeader("ETag"))
        }
        val activity = full.body["rows"].values().associate { it["id"].asLong() to it["activity"].asString() }
        assertTrue(activity.getValue(films[0]) < activity.getValue(films[2]))
    }

    @Test
    fun `the overlays say which titles are on a server you may use`() {
        val me = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Op de server", 2020, 7.0, null, groupId)
        val other = fixtures.movie("Niet op de server", 2020, 7.0, null, groupId)
        val show = fixtures.show("Serie op de server", listOf(1), 0, 0, "ended", groupId)
        val tmdb = System.nanoTime() % 1_000_000_000
        db.execute("update title set tmdb_id = $tmdb where id = $film")
        db.execute("update title set tmdb_id = ${tmdb + 1} where id = ${show.id}")
        val connection =
            db
                .fetchOne(
                    "insert into connection (owner_id, kind, name, base_url, api_key_enc) " +
                        "values (${me.id}, 'jellyfin', 'Thuisserver', 'http://jellyfin.test', '\\x00') returning id",
                )!!
                .get(0, Long::class.java)
        db.execute(
            "insert into library_item (connection_id, server_item_id, kind, tmdb_id) values " +
                "($connection, 'a', 'movie', $tmdb), ($connection, 'b', 'show', ${tmdb + 1})",
        )
        val api = loggedIn(me)

        val films = api.get("/api/v1/groups/$slug/films/me")
        val shows = api.get("/api/v1/groups/$slug/shows/me")

        assertEquals(setOf("$film"), films.body["servers"].propertyNames().toSet(), "$films")
        assertEquals("Thuisserver", films.body["servers"]["$film"][0]["connectionName"].asString())
        assertNull(films.body["servers"].get("$other"))
        assertEquals(setOf("${show.id}"), shows.body["servers"].propertyNames().toSet(), "$shows")
    }

    @Test
    fun `a logged playback changes the ETag too`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        val api = loggedIn(me)
        val etag = api.get("/api/v1/groups/$slug/films").raw.getHeader("ETag")!!

        events.publishEvent(PlaybackLogged(me.id, film))

        assertEquals(200, conditional(api, "/api/v1/groups/$slug/films", etag))
    }

    @Test
    fun `outsiders see a public group with public profiles only, private groups not at all`() {
        val open = fixtures.user(profilePublic = true)
        val closed = fixtures.user()
        val (publicId, publicSlug) = fixtures.group(public = true, members = arrayOf(open, closed))
        val (privateId, privateSlug) = fixtures.group(members = arrayOf(open))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, publicId)
        fixtures.onGroupList(privateId, film)
        loggedIn(open).post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 9.0, "review" to "Top"),
            ),
        )
        loggedIn(closed).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 4.0)))

        val anonymous = client().init().get("/api/v1/groups/$publicSlug/films?lang=en")
        val stranger = loggedIn(fixtures.user()).get("/api/v1/groups/$publicSlug/films")

        assertEquals(200, anonymous.status, "$anonymous")
        assertEquals(listOf(open.id), anonymous.body["members"].values().map { it["id"].asLong() })
        assertEquals(listOf(open.id), anonymous.body["rows"][0]["ops"].values().map { it["u"].asLong() })
        assertEquals(9.0, anonymous.body["rows"][0]["groupAvg"].asDouble())
        assertEquals(listOf(open.id), stranger.body["rows"][0]["ops"].values().map { it["u"].asLong() })
        assertEquals(404, client().init().get("/api/v1/groups/$privateSlug/films").status)
        assertEquals(401, client().init().get("/api/v1/groups/$publicSlug/films/me").status)
    }

    @Test
    fun `people without the films permission don't show`() {
        val me = fixtures.user()
        val showsOnly = fixtures.user(permissions = setOf(Permission.SHOWS))
        val (groupId, slug) = fixtures.group(members = arrayOf(me, showsOnly))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(showsOnly).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))

        val list = loggedIn(me).get("/api/v1/groups/$slug/films")

        assertEquals(0, list.body["rows"][0]["ops"].size())
    }

    @Test
    fun `overlay and Openstaand`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim, bas))
        val bothSaw = fixtures.movie("Twee zagen 'm", 2020, 7.0, null, groupId)
        val oneSaw = fixtures.movie("Eén zag 'm", 2020, 7.0, null, groupId)
        val wish = fixtures.movie("Wil zien", 2020, 7.0, null, groupId)
        val noScore = fixtures.movie("Geen cijfer", 2020, 7.0, null, groupId)
        val notSeen = fixtures.movie("Niet gezien", 2020, 7.0, null, groupId)
        listOf(kim, bas).forEach { loggedIn(it).put("/api/v1/titles/$bothSaw/state", mapOf("a" to "yes")) }
        loggedIn(kim).post(
            "/api/v1/titles/$oneSaw/log",
            mapOf("mode" to "unchanged", "watch" to mapOf("precision" to "none", "with" to listOf(me.id))),
        )
        val api = loggedIn(me)
        api.put("/api/v1/titles/$wish/state", mapOf("w" to true))
        api.put("/api/v1/titles/$noScore/state", mapOf("a" to "yes"))
        api.put("/api/v1/titles/$notSeen/state", mapOf("a" to "no"))
        api.put("/api/v1/me/reviewer-pins", mapOf("userIds" to listOf(kim.id, fixtures.user().id)))

        val overlay = api.get("/api/v1/groups/$slug/films/me")
        val open = api.get("/api/v1/groups/$slug/outstanding")

        assertEquals(200, overlay.status, "$overlay")
        assertEquals(listOf(kim.id), overlay.body["pins"].values().map { it.asLong() })
        assertEquals(setOf("$wish", "$noScore", "$notSeen"), overlay.body["mine"].propertyNames().toSet())
        assertEquals("no", overlay.body["mine"]["$notSeen"]["a"].asString())
        // Answered: Geen cijfer (yes) and Niet gezien (no); Wil zien is a flag, not an answer.
        assertEquals(40, overlay.body["filled"]["pct"].asInt())
        assertEquals(2, overlay.body["open"]["todo"].asInt())
        assertEquals(listOf(bothSaw, oneSaw), open.body["todo"].values().map { it["id"].asLong() })
        assertEquals(2, open.body["todo"][0]["seenBy"].asInt())
        assertEquals(
            setOf(wish, oneSaw),
            open.body["forYou"]
                .values()
                .map { it["id"].asLong() }
                .toSet(),
        )
        assertEquals(
            kim.id,
            open.body["forYou"]
                .values()
                .first { it["id"].asLong() == oneSaw }["suggestedBy"]
                .asLong(),
        )
        assertEquals(listOf(noScore), open.body["noScore"].values().map { it["id"].asLong() })
        assertEquals(listOf(notSeen), open.body["notSeen"].values().map { it["id"].asLong() })
    }

    @Test
    fun `members put titles on the list, the adder or an admin takes them off`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val admin = fixtures.admin()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim, admin))
        val film = fixtures.movie()
        val api = loggedIn(me)

        val added = api.post("/api/v1/groups/$slug/titles/$film")
        val again = api.post("/api/v1/groups/$slug/titles/$film")
        val list = api.get("/api/v1/groups/$slug/films")
        val notYours = loggedIn(kim).delete("/api/v1/groups/$slug/titles/$film")
        val byAdmin = loggedIn(admin).delete("/api/v1/groups/$slug/titles/$film")

        assertEquals(201, added.status, "$added")
        assertEquals(204, again.status)
        assertEquals(me.id, list.body["rows"][0]["addedBy"].asLong())
        assertEquals(403, notYours.status)
        assertEquals(204, byAdmin.status)
        assertEquals(0, api.get("/api/v1/groups/$slug/films").body["rows"].size())
        assertEquals(404, loggedIn(fixtures.user()).post("/api/v1/groups/$slug/titles/$film").status)
        assertEquals(404, api.post("/api/v1/groups/$slug/titles/999999999").status)
    }

    private fun conditional(
        api: ApiClient,
        path: String,
        etag: String,
    ): Int {
        val request = MockMvcRequestBuilders.request(HttpMethod.GET, path).header("If-None-Match", etag)
        api.cookies.forEach { (name, value) -> request.cookie(jakarta.servlet.http.Cookie(name, value)) }
        return mockMvc
            .perform(request)
            .andReturn()
            .response.status
    }
}
