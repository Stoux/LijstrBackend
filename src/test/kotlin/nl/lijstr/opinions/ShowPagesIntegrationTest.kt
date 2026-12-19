package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShowPagesIntegrationTest : IntegrationTest() {
    private fun viewer() = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))

    @Test
    fun `show page with seasons, heatmap incl IMDb, people and your side`() {
        val me = viewer()
        val kim = viewer()
        val bas = viewer()
        // Without the series permission: not part of the group's series, so not "not filled in" either.
        val filmsOnly = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim, bas, filmsOnly))
        val show = fixtures.show("Severance-ish", listOf(2, 2), 1, 0, "returning", groupId)
        val kimApi = loggedIn(kim)
        kimApi.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        kimApi.put("/api/v1/episodes/${show.ep(1, 1)}/opinion", mapOf("s" to 8.0))
        kimApi.post(
            "/api/v1/shows/${show.id}/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.5, "review" to "Ijzersterk"),
            ),
        )
        kimApi.post(
            "/api/v1/shows/${show.id}/log",
            mapOf("season" to 1, "mode" to "new", "rating" to mapOf("s" to 7.0, "review" to "Traag begin")),
        )
        val myApi = loggedIn(me)
        myApi.post("/api/v1/episodes/${show.ep(1, 1)}/checkin")
        val reply = mapOf("bodyMd" to "Eens", "onUser" to kim.id, "season" to 1)
        assertEquals(201, myApi.post("/api/v1/titles/${show.id}/comments", reply).status)
        val seasonThread = myApi.get("/api/v1/titles/${show.id}/comments?group=$slug&on=${kim.id}&season=1")
        val seriesThread = myApi.get("/api/v1/titles/${show.id}/comments?group=$slug&on=${kim.id}")

        val page = myApi.get("/api/v1/shows/${show.id}")

        assertEquals(200, page.status, "$page")
        assertEquals(slug, page.body["group"]["slug"].asString())
        assertEquals("returning", page.body["status"].asString())
        assertEquals(listOf(1, 2), page.body["seasons"].values().map { it["n"].asInt() })
        assertEquals(1, page.body["seasons"][1]["aired"].asInt())
        assertEquals(8.0, page.body["seasons"][0]["imdb"].asDouble())
        val heat = page.body["heat"].values().toList()
        val kimRow = heat.first { it.has("u") && it["u"].asLong() == kim.id }
        assertEquals(7.0, kimRow["cells"][0]["score"].asDouble())
        assertEquals(1, kimRow["cells"][0]["k"].asInt())
        assertEquals(50, kimRow["cells"][0]["seenPct"].asInt())
        assertTrue(heat.any { !it.has("u") })
        val (kimPerson, mePerson) = page.body["people"].values().toList()
        assertEquals(listOf(kim.id, me.id), listOf(kimPerson, mePerson).map { it["user"]["id"].asLong() })
        assertEquals("S1E1", mePerson["progress"]["text"].asString())
        assertEquals("Ijzersterk", kimPerson["review"].asString())
        assertEquals(8.5, kimPerson["s"].asDouble())
        assertEquals(0, kimPerson["replies"].asInt())
        assertEquals("Traag begin", kimPerson["seasons"][0]["review"].asString())
        assertEquals(1, kimPerson["seasons"][0]["replies"].asInt())
        assertEquals(listOf(bas.id), page.body["notFilled"].values().map { it["id"].asLong() })
        // The list counts reviews from these: one on the series, one on a season.
        val ops = myApi.get("/api/v1/groups/$slug/shows").body["rows"][0]["ops"].values()
        val kimOp = ops.single { it["u"].asLong() == kim.id }
        assertEquals(true, kimOp["r"].asBoolean())
        assertEquals(1, kimOp["sr"].asInt())
        assertEquals(listOf("Eens"), seasonThread.body.values().map { it["bodyMd"].asString() })
        assertEquals(0, seriesThread.body.size())
        assertEquals("S1E1", kimPerson["progress"]["text"].asString())
        assertEquals(8.5, page.body["totals"]["groupAvg"].asDouble())
        assertEquals("S1E1", page.body["me"]["progress"]["text"].asString())
        assertEquals(404, loggedIn(me).get("/api/v1/shows/${fixtures.movie()}").status)
    }

    @Test
    fun `your own review without a score is on the page, members-only and without a group too`() {
        val me = viewer()
        val kim = viewer()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val show = fixtures.show("Praatserie", listOf(2), 0, 0, "ended", groupId)
        val alone = fixtures.show("Alleen", listOf(2), 0, 0, "ended")
        val api = loggedIn(me)
        listOf(show, alone).forEach {
            api.post(
                "/api/v1/shows/${it.id}/log",
                mapOf("mode" to "new", "rating" to mapOf("review" to "Klassieker", "visibility" to "members")),
            )
        }

        val mine = api.get("/api/v1/shows/${show.id}?group=$slug").body["people"].single()
        assertEquals(me.id to "Klassieker", mine["user"]["id"].asLong() to mine["review"].asString())
        assertEquals(
            "Klassieker",
            api
                .get("/api/v1/shows/${alone.id}")
                .body["people"]
                .single()["review"]
                .asString(),
        )
        val groupless = viewer()
        val solo = loggedIn(groupless)
        solo.post(
            "/api/v1/shows/${alone.id}/log",
            mapOf("mode" to "new", "rating" to mapOf("s" to 7.5, "review" to "Solo", "visibility" to "members")),
        )
        val page = solo.get("/api/v1/shows/${alone.id}").body
        assertEquals("Solo", page["people"].single()["review"].asString())
        assertEquals(7.5, page["totals"]["mine"].asDouble())
        assertEquals(0, page["totals"]["groupN"].asInt())
    }

    @Test
    fun `season and episode pages with cells, tallies and your own row`() {
        val me = viewer()
        val kim = viewer()
        val bas = viewer()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim, bas))
        val show = fixtures.show("Testserie", listOf(2), 0, 0, "ended", groupId)
        val ep = show.ep(1, 1)
        loggedIn(kim).post("/api/v1/episodes/$ep/checkin")
        loggedIn(kim).put("/api/v1/episodes/$ep/opinion", mapOf("s" to 9.0))
        loggedIn(kim).put("/api/v1/episodes/$ep/reactions/🔥")
        loggedIn(bas).put("/api/v1/episodes/$ep/opinion", mapOf("t" to -1))
        loggedIn(
            kim,
        ).post("/api/v1/titles/${show.id}/comments", mapOf("bodyMd" to "Wat een opening", "episodeId" to ep))
        loggedIn(kim).post(
            "/api/v1/shows/${show.id}/log",
            mapOf(
                "season" to 1,
                "mode" to "new",
                "rating" to mapOf("s" to 8.0),
            ),
        )
        val api = loggedIn(me)
        api.put("/api/v1/episodes/$ep/opinion", mapOf("t" to 1))

        val season = api.get("/api/v1/shows/${show.id}/seasons/1")
        val episode = api.get("/api/v1/episodes/$ep")

        assertEquals(200, season.status, "$season")
        assertEquals(2, season.body["episodes"].size())
        val kimCells = season.body["cells"].values().first { it["u"].asLong() == kim.id }
        assertEquals(true, kimCells["rows"][0]["seen"].asBoolean())
        assertEquals("Wat een opening", kimCells["rows"][0]["note"]["text"].asString())
        assertNull(kimCells["rows"][1]["note"])
        assertEquals(9.0, kimCells["rows"][0]["s"].asDouble())
        val tally = season.body["tally"][0]
        assertEquals(1, tally["down"].asInt())
        assertEquals(9.0, tally["avg"].asDouble())
        assertEquals(true, tally["split"].asBoolean())
        assertEquals("🔥", tally["top"][0]["emoji"].asString())
        assertEquals(8.0, season.body["reviews"][0]["rating"]["s"].asDouble())
        assertEquals(1, season.body["mine"][0]["t"].asInt())
        assertEquals(200, episode.status, "$episode")
        assertEquals(
            setOf(me.id, kim.id, bas.id),
            episode.body["people"]
                .values()
                .map { it["user"]["id"].asLong() }
                .toSet(),
        )
        assertEquals(1, season.body["cells"].values().count { it["u"].asLong() == me.id })
        assertEquals(1, episode.body["mine"]["t"].asInt())
        assertEquals(404, api.get("/api/v1/shows/${show.id}/seasons/7").status)
    }

    @Test
    fun `the iCal feed stops with the account and is throttled`() {
        val me = viewer()
        val token =
            loggedIn(me)
                .post("/api/v1/me/ical")
                .body["url"]
                .asString()
                .substringAfterLast("/")
                .removeSuffix(".ics")
        val before = client().get("/api/v1/ical/$token.ics").status

        db.execute("update app_user set deactivated_at = now() where id = ${me.id}")
        val after = client().get("/api/v1/ical/$token.ics").status
        // A guessed token is a 404 until the same token comes too often.
        val hammered = (1..31).map { client().get("/api/v1/ical/vast-$token.ics").status }.toSet()

        assertEquals(200, before)
        assertEquals(404, after)
        assertEquals(setOf(404, 429), hammered)
    }

    @Test
    fun `Up next, calendar and the iCal feed`() {
        val api = loggedIn(viewer())
        val watching = fixtures.show("Kijk ik", listOf(2, 2), 1)
        val wished = fixtures.show("Wil ik zien", listOf(1, 2), 2)
        val film = fixtures.movie("Komt uit")
        db.execute(
            "update title set release_date = current_date + 3, backdrop_path = '/achter.jpg' " +
                "where id in ($film, ${watching.id})",
        )
        api.post("/api/v1/episodes/${watching.ep(1, 1)}/checkin")
        api.put("/api/v1/titles/${wished.id}/state", mapOf("w" to true))
        api.put("/api/v1/titles/$film/state", mapOf("w" to true))

        val upNext = api.get("/api/v1/me/up-next")
        val calendar = api.get("/api/v1/me/calendar")
        val release = calendar.body["items"].values().single { it["kind"].asString() == "release" }
        assertEquals(film, release["show"]["id"].asLong())
        assertEquals("wish", release["layer"].asString())
        assertTrue(upNext.body[0]["show"]["backdrop"].asString().endsWith("/achter.jpg"))
        val onlyWatching = api.get("/api/v1/me/calendar?layers=watching")
        val noFeed = api.get("/api/v1/me/ical")
        val feed = api.post("/api/v1/me/ical")
        val token =
            feed.body["url"]
                .asString()
                .substringAfterLast("/")
                .removeSuffix(".ics")
        val ics = client().get("/api/v1/ical/$token.ics")

        assertEquals(watching.ep(1, 2), upNext.body[0]["ep"]["id"].asLong())
        assertEquals(2, upNext.body[0]["behind"].asInt())
        val items = calendar.body["items"].values().filter { it.has("ep") }
        assertTrue(items.any { it["ep"]["id"].asLong() == watching.ep(2, 2) && it["layer"].asString() == "watching" })
        assertTrue(
            items.any {
                it["ep"]["id"].asLong() == wished.ep(2, 1) && it["kind"].asString() == "premiere" &&
                    it["layer"].asString() == "wish"
            },
        )
        assertTrue(items.none { it["ep"]["id"].asLong() == wished.ep(2, 2) })
        assertEquals(2, calendar.body["backlog"].asInt())
        assertTrue(onlyWatching.body["items"].values().all { it["layer"].asString() == "watching" })
        assertTrue(noFeed.body["url"].isNull)
        assertEquals(200, ics.status, "$ics")
        val text = ics.raw.contentAsString
        assertTrue(text.startsWith("BEGIN:VCALENDAR\r\n"), text)
        assertTrue("UID:episode-${watching.ep(2, 2)}@lijstr.nl" in text, text)
        assertTrue("SUMMARY:Kijk ik S2E2 · S2E2" in text, text)
        assertTrue("URL:https://lijstr.test/series/${watching.id}/aflevering/${watching.ep(2, 2)}\r\n" in text, text)
        api.delete("/api/v1/me/ical")
        assertEquals(404, client().get("/api/v1/ical/$token.ics").status)
        assertEquals(
            "bad_range",
            api.get("/api/v1/me/calendar?from=2026-01-01&to=2028-01-01").body["reason"].asString(),
        )
    }

    @Test
    fun `profile series with tracked shows, the user block and readable reviews`() {
        val me = viewer()
        val kim = viewer()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val listed = fixtures.show("Op de lijst", listOf(2), 0, 0, "ended", groupId)
        val tracked = fixtures.show("Alleen van mij", listOf(3))
        fixtures.show("Niet gevolgd", listOf(1))
        val api = loggedIn(me)
        api.put("/api/v1/shows/${listed.id}/seasons", mapOf("states" to listOf(mapOf("n" to 1, "state" to "all"))))
        api.post("/api/v1/episodes/${tracked.ep(1, 1)}/checkin")
        api.post(
            "/api/v1/shows/${listed.id}/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Alleen voor leden", "visibility" to "members"),
            ),
        )

        val own = api.get("/api/v1/users/${me.username}/shows")
        val kims = loggedIn(kim).get("/api/v1/users/${me.username}/shows")

        assertEquals(200, own.status, "$own")
        assertEquals(me.id, own.body["user"]["user"]["id"].asLong())
        assertEquals(false, own.body["user"]["profilePublic"].asBoolean())
        assertEquals(3, own.body["stats"]["episodes"].asInt())
        assertEquals(1, own.body["stats"]["finished"].asInt())
        val ids = kims.body["shows"].values().associateBy { it["id"].asLong() }
        assertEquals(setOf(listed.id, tracked.id), ids.keys)
        assertEquals("Alleen voor leden", ids.getValue(listed.id)["review"].asString())
        // Bulk season states write no dated watches: only the check-in is in the diary.
        val diary = kims.body["diary"].values().single()
        assertEquals(tracked.id, diary["id"].asLong())
        assertEquals(listOf(1, 1), listOf(diary["s"].asInt(), diary["e"].asInt()))
        assertEquals("exact", diary["precision"].asString())
        assertEquals(404, client().get("/api/v1/users/${me.username}/shows").status)
    }

    private fun tools.jackson.databind.JsonNode.single() = values().single()
}
