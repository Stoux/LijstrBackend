package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.support.ApiClient
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import tools.jackson.databind.JsonNode
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SeriesIntegrationTest : IntegrationTest() {
    private fun viewer() = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))

    @Test
    fun `writing about shows needs the shows permission`() {
        val show = fixtures.show(episodeCounts = listOf(1))
        val film = fixtures.movie("Mag wel")
        val api = loggedIn(fixtures.user(permissions = setOf(Permission.MOVIES)))

        assertEquals(403, api.put("/api/v1/titles/${show.id}/state", mapOf("a" to "yes")).status)
        assertEquals(
            403,
            api.post("/api/v1/titles/${show.id}/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0))).status,
        )
        assertEquals(403, api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin").status)
        assertEquals(200, api.put("/api/v1/titles/$film/state", mapOf("a" to "yes")).status)
    }

    @Test
    fun `check-in moves progress and Up next, the season finale asks for a score`() {
        val me = viewer()
        val show = fixtures.show(episodeCounts = listOf(2, 3))
        val api = loggedIn(me)
        api.put("/api/v1/titles/${show.id}/state", mapOf("w" to true))

        val first = api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        api.put("/api/v1/episodes/${show.ep(1, 1)}/opinion", mapOf("s" to 8.0))
        val finale = api.post("/api/v1/episodes/${show.ep(1, 2)}/checkin")
        api.put("/api/v1/episodes/${show.ep(1, 2)}/opinion", mapOf("s" to 9.0))

        assertEquals(200, first.status, "$first")
        assertEquals("S1E1", first.body["progress"]["text"].asString())
        assertEquals(show.ep(1, 2), first.body["upNext"]["id"].asLong())
        assertEquals(true, first.body["mine"]["seen"].asBoolean())
        assertNull(first.body.get("finale"))
        assertEquals(1, finale.body["finale"]["n"].asInt())
        assertEquals(8.0, finale.body["finale"]["calculated"].asDouble())
        assertEquals(show.ep(2, 1), finale.body["upNext"]["id"].asLong())

        val mine = api.get("/api/v1/titles/${show.id}/me")
        assertEquals("yes", mine.body["a"].asString())
        assertEquals(false, mine.body["w"].asBoolean())

        val undone = api.delete("/api/v1/watches/${finale.body["watchId"].asLong()}")
        assertEquals(200, undone.status, "$undone")
    }

    @Test
    fun `episode opinions overwrite, reactions toggle, bad input is refused`() {
        val api = loggedIn(viewer())
        val ep = fixtures.show().ep(1, 1)

        api.put("/api/v1/episodes/$ep/opinion", mapOf("s" to 7.5, "t" to 1))
        val changed = api.put("/api/v1/episodes/$ep/opinion", mapOf("t" to -1))
        api.put("/api/v1/episodes/$ep/reactions/🔥")
        val reacted = api.put("/api/v1/episodes/$ep/reactions/😂")
        val removed = api.delete("/api/v1/episodes/$ep/reactions/🔥")

        assertNull(changed.body.get("s"))
        assertEquals(-1, changed.body["t"].asInt())
        assertEquals(listOf("🔥", "😂"), reacted.body["reactions"].values().map { it.asString() })
        assertEquals(listOf("😂"), removed.body["reactions"].values().map { it.asString() })
        assertEquals(
            "invalid_thumb",
            api.put("/api/v1/episodes/$ep/opinion", mapOf("t" to 2)).body["reason"].asString(),
        )
        assertEquals(
            "invalid_score",
            api.put("/api/v1/episodes/$ep/opinion", mapOf("s" to 0.5)).body["reason"].asString(),
        )
        assertEquals("invalid_emoji", api.put("/api/v1/episodes/$ep/reactions/abc").body["reason"].asString())
        assertEquals(404, api.put("/api/v1/episodes/999999999/opinion", mapOf("t" to 1)).status)
    }

    @Test
    fun `a whole series at once, then undo`() {
        val api = loggedIn(viewer())
        val show = fixtures.show(episodeCounts = listOf(3, 3, 3))

        val entered =
            api.put(
                "/api/v1/shows/${show.id}/seasons",
                mapOf(
                    "states" to
                        listOf(
                            mapOf("n" to 1, "state" to "all"),
                            mapOf("n" to 2, "state" to "upto", "upto" to 2),
                            mapOf("n" to 3, "state" to "unsure"),
                        ),
                ),
            )
        val undone = api.post("/api/v1/shows/undo/${entered.body["undo"].asString()}")

        assertEquals(200, entered.status, "$entered")
        assertEquals("S2E2 + ?", entered.body["progress"]["text"].asString())
        assertEquals("yes", entered.body["a"].asString())
        assertEquals(3, entered.body["seasonStates"].size())
        assertEquals(0, undone.body["seasonStates"].size())
        assertEquals("none", undone.body["a"].asString())
        assertEquals(
            "unknown_season",
            api
                .put(
                    "/api/v1/shows/${show.id}/seasons",
                    mapOf("states" to listOf(mapOf("n" to 9, "state" to "all"))),
                ).body["reason"]
                .asString(),
        )
        assertEquals(
            "invalid_upto",
            api
                .put(
                    "/api/v1/shows/${show.id}/seasons",
                    mapOf("states" to listOf(mapOf("n" to 1, "state" to "upto"))),
                ).body["reason"]
                .asString(),
        )
    }

    @Test
    fun `season and series scores, wil stoppen, settings`() {
        val api = loggedIn(viewer())
        val show = fixtures.show(episodeCounts = listOf(2, 2), specials = 1)
        api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")

        val season =
            api.post(
                "/api/v1/shows/${show.id}/log",
                mapOf(
                    "season" to 1,
                    "mode" to "new",
                    "rating" to mapOf("s" to 7.0, "review" to "Sterk begin"),
                ),
            )
        val stopped =
            api.post(
                "/api/v1/shows/${show.id}/log",
                mapOf(
                    "mode" to "new",
                    "rating" to mapOf("s" to 6.0),
                    "stop" to true,
                ),
            )
        val auto = api.put("/api/v1/shows/${show.id}/settings", mapOf("status" to "auto", "includeSpecials" to "on"))

        assertEquals(7.0, season.body["seasonRatings"][0]["rating"]["s"].asDouble())
        assertEquals(6.0, stopped.body["rating"]["s"].asDouble())
        assertEquals("stopped", stopped.body["status"].asString())
        assertEquals(true, stopped.body["statusSet"].asBoolean())
        assertNull(stopped.body.get("upNext"))
        assertEquals(false, auto.body["statusSet"].asBoolean())
        assertEquals(true, auto.body["includeSpecials"].asBoolean())
        assertEquals(5, auto.body["progress"]["aired"].asInt())
        assertEquals(400, api.put("/api/v1/shows/${show.id}/settings", mapOf("status" to "asked")).status)
    }

    @Test
    fun `a rewatch runs next to the first run`() {
        val api = loggedIn(viewer())
        val show = fixtures.show(episodeCounts = listOf(2), status = "ended")
        api.put("/api/v1/shows/${show.id}/seasons", mapOf("states" to listOf(mapOf("n" to 1, "state" to "all"))))

        val started = api.post("/api/v1/shows/${show.id}/rewatch")
        val again = api.post("/api/v1/shows/${show.id}/rewatch")
        val rewatched = api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin", mapOf("run" to true))
        val stopped = api.delete("/api/v1/shows/${show.id}/rewatch")

        assertEquals(show.ep(1, 1), started.body["upNext"]["id"].asLong())
        assertEquals("finished", started.body["status"].asString())
        assertEquals(409, again.status)
        assertEquals("S1E1", rewatched.body["progress"]["text"].asString())
        assertNull(rewatched.body.get("finale"))
        assertNull(stopped.body.get("run"))
        assertEquals("✓", stopped.body["progress"]["text"].asString())
        assertEquals(404, api.delete("/api/v1/shows/${show.id}/rewatch").status)
        assertEquals(
            "no_run",
            api.post("/api/v1/episodes/${show.ep(1, 2)}/checkin", mapOf("run" to true)).body["reason"].asString(),
        )
    }

    @Test
    fun `the series list shows listed and tracked shows with everyone's progress and season bars`() {
        val me = viewer()
        val kim = viewer()
        val filmsOnly = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim, filmsOnly))
        val show = fixtures.show("Testserie", listOf(2, 2), 0, 0, "returning", groupId)
        fixtures.show(title = "Niet op de lijst")
        val kimsOwn = fixtures.show(title = "Kijkt Kim")
        val filmsOnlyShow = fixtures.show(title = "Zonder series-recht")
        val kimApi = loggedIn(kim)
        kimApi.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        kimApi.put("/api/v1/episodes/${show.ep(1, 1)}/opinion", mapOf("s" to 9.0))
        kimApi.post("/api/v1/episodes/${kimsOwn.ep(1, 1)}/checkin")
        loggedIn(filmsOnly).post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        loggedIn(filmsOnly).post("/api/v1/episodes/${filmsOnlyShow.ep(1, 1)}/checkin")
        val api = loggedIn(me)

        val list = api.get("/api/v1/groups/$slug/shows")
        val etag = list.raw.getHeader("ETag")!!
        val same = conditional(api, "/api/v1/groups/$slug/shows", etag)
        api.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        val overlay = api.get("/api/v1/groups/$slug/shows/me")

        assertEquals(200, list.status, "$list")
        val rows = list.body["rows"].values().associateBy { it["id"].asLong() }
        assertEquals(setOf(show.id, kimsOwn.id), rows.keys)
        assertEquals(false, rows.getValue(kimsOwn.id)["listed"].asBoolean())
        val row = rows.getValue(show.id)
        assertEquals(true, row["listed"].asBoolean())
        assertEquals("returning", row["status"].asString())
        assertEquals(2, row["seasons"].asInt())
        val kimOp = row["ops"].single()
        assertEquals(kim.id, kimOp["u"].asLong())
        assertEquals("S1E1", kimOp["t"].asString())
        assertEquals(9.0, kimOp["s"].asDouble())
        assertEquals(listOf(50, 0), kimOp["bars"].values().map { it["p"].asInt() })
        assertEquals(2, kimOp["bars"][0]["k"].asInt())
        assertEquals(304, same)
        assertEquals("S1E1", overlay.body["mine"]["${show.id}"]["t"].asString())
        assertEquals(1, overlay.body["upNext"].asInt())
        assertEquals(3, overlay.body["behind"].asInt())
        assertEquals(404, loggedIn(viewer()).get("/api/v1/groups/$slug/shows").status)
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

    private fun JsonNode.single() = values().single()
}
