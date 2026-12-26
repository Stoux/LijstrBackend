package nl.lijstr.opinions

import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TitlePageIntegrationTest : IntegrationTest() {
    @Test
    fun `the group's people, scores first, with earlier versions and threads`() {
        val me = fixtures.user()
        val kim = fixtures.user(displayName = "Kim Test")
        val bas = fixtures.user(displayName = "Bas Test")
        val noa = fixtures.user(displayName = "Noa Test")
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim, bas, noa))
        val film = fixtures.movie("Druk", 2020, 7.7, "Een rondje", groupId)
        loggedIn(kim).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))
        loggedIn(kim).post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Beter"),
            ),
        )
        loggedIn(bas).put("/api/v1/titles/$film/state", mapOf("w" to true))
        loggedIn(noa).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 9.0)))
        val api = loggedIn(me)
        api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0)))
        api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Echt?", "onUser" to kim.id))

        val page = api.get("/api/v1/titles/$film")

        assertEquals(200, page.status, "$page")
        assertEquals("Druk", page.body["title"]["title"].asString())
        assertEquals("Een rondje", page.body["title"]["subtitle"].asString())
        assertEquals(slug, page.body["group"]["slug"].asString())
        assertEquals(true, page.body["lists"][0]["onList"].asBoolean())
        assertEquals(7.0, page.body["totals"]["mine"].asDouble())
        assertEquals(8.0, page.body["totals"]["groupAvg"].asDouble())
        assertEquals(3, page.body["totals"]["groupN"].asInt())
        assertEquals(7.0, page.body["me"]["rating"]["s"].asDouble())
        val people = page.body["people"].values().toList()
        assertEquals(listOf(noa.id, kim.id, bas.id), people.map { it["user"]["id"].asLong() })
        assertEquals("Beter", people[1]["review"].asString())
        assertEquals(listOf(6.0), people[1]["earlier"].values().map { it["s"].asDouble() })
        assertEquals(1, people[1]["replies"].asInt())
        assertEquals(true, people[2]["w"].asBoolean())
    }

    @Test
    fun `an old answer without a score shows under earlier, between the ratings by date`() {
        val me = fixtures.user()
        val kim = fixtures.user(displayName = "Kim Test")
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Druk", 2020, 7.7, null, groupId)
        loggedIn(kim).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))
        loggedIn(kim).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 8.0)))
        // old Lijstr: "nee" in 2017, long before both scores
        for (user in listOf(kim, me)) {
            db
                .insertInto(ANSWER_VERSION)
                .set(ANSWER_VERSION.USER_ID, user.id)
                .set(ANSWER_VERSION.TITLE_ID, film)
                .set(ANSWER_VERSION.ANSWER, "no")
                .set(ANSWER_VERSION.CREATED_AT, OffsetDateTime.parse("2017-02-10T20:00:00+01:00"))
                .set(ANSWER_VERSION.SUPERSEDED_AT, OffsetDateTime.parse("2018-01-01T20:00:00+01:00"))
                .execute()
        }

        val page = loggedIn(me).get("/api/v1/titles/$film").body
        val earlier = page["people"][0]["earlier"].values().toList()
        assertEquals(listOf("6.0", "no"), earlier.map { it["s"].asString().ifEmpty { it["answer"].asString() } })
        assertEquals(listOf("no"), page["me"]["earlier"].values().map { it["answer"].asString() })
    }

    @Test
    fun `people who filled in nothing are listed apart, also after taking an answer back`() {
        val me = fixtures.user()
        val kim = fixtures.user(displayName = "Kim Test")
        val bas = fixtures.user(displayName = "Bas Test")
        val noa = fixtures.user(displayName = "Noa Test")
        val gone = fixtures.user(displayName = "Weg Test")
        val (groupId, slug) = fixtures.group(public = true, members = arrayOf(me, kim, bas, noa, gone))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        db.execute("update app_user set deactivated_at = now() where id = ${gone.id}")
        loggedIn(kim).put("/api/v1/titles/$film/state", mapOf("a" to "no"))
        loggedIn(noa).put("/api/v1/titles/$film/state", mapOf("a" to "no"))
        loggedIn(noa).put("/api/v1/titles/$film/state", mapOf("a" to "none"))

        val page = loggedIn(me).get("/api/v1/titles/$film").body
        val visitor = client().init().get("/api/v1/titles/$film?group=$slug").body

        assertEquals(listOf(kim.id), page["people"].values().map { it["user"]["id"].asLong() })
        assertEquals(listOf(bas.id, noa.id), page["notFilled"].values().map { it["id"].asLong() })
        // Private profiles don't show to outsiders, here neither.
        assertEquals(0, visitor["notFilled"].size())
    }

    @Test
    fun `outsiders see public profiles in a public group and no members-only reviews`() {
        val open = fixtures.user(profilePublic = true)
        val closed = fixtures.user()
        val (groupId, slug) = fixtures.group(public = true, members = arrayOf(open, closed))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(open).post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Alleen voor leden", "visibility" to "members"),
            ),
        )
        loggedIn(closed).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 5.0)))

        val page = client().init().get("/api/v1/titles/$film?group=$slug")
        val noGroup = client().init().get("/api/v1/titles/$film")

        assertEquals(200, page.status, "$page")
        assertEquals(listOf(open.id), page.body["people"].values().map { it["user"]["id"].asLong() })
        assertNull(page.body["people"][0].get("review"))
        assertNull(page.body.get("me"))
        assertEquals(0, noGroup.body["people"].size())
        assertEquals(404, client().init().get("/api/v1/titles/999999999").status)
        assertEquals(404, client().init().get("/api/v1/titles/$film?group=bestaat-niet").status)
    }

    @Test
    fun `threads on a person, discussion one level deep, only for people you share a group with`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val stranger = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(kim).put("/api/v1/titles/$film/state", mapOf("a" to "no"))
        val api = loggedIn(me)

        val reply = api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Moet je zien!", "onUser" to kim.id))
        val top = api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Wie kijkt mee?"))
        val answer =
            loggedIn(kim).post(
                "/api/v1/titles/$film/comments",
                mapOf(
                    "bodyMd" to "Ik!",
                    "parentId" to top.body["id"].asLong(),
                ),
            )
        val tooDeep =
            api.post(
                "/api/v1/titles/$film/comments",
                mapOf("bodyMd" to "Nee", "parentId" to answer.body["id"].asLong()),
            )
        val onStranger = api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Hoi", "onUser" to stranger.id))
        val edited = api.patch("/api/v1/comments/${reply.body["id"].asLong()}", mapOf("bodyMd" to "Moet je echt zien!"))
        val notMine = loggedIn(kim).delete("/api/v1/comments/${reply.body["id"].asLong()}")
        api.delete("/api/v1/comments/${top.body["id"].asLong()}")

        val thread = api.get("/api/v1/titles/$film/comments?group=$slug&on=${kim.id}")
        val discussion = api.get("/api/v1/titles/$film/comments?group=$slug")

        assertEquals(201, reply.status, "$reply")
        assertEquals("bad_parent", tooDeep.body["reason"].asString())
        assertEquals(404, onStranger.status)
        assertEquals("Moet je echt zien!", edited.body["bodyMd"].asString())
        assertEquals(404, notMine.status)
        assertEquals(listOf("Moet je echt zien!"), thread.body.values().map { it["bodyMd"].asString() })
        assertEquals(listOf(true, false), discussion.body.values().map { it["deleted"].asBoolean() })
        assertNull(discussion.body[0].get("bodyMd"))
        assertEquals(404, client().init().get("/api/v1/titles/$film/comments?group=$slug").status)
    }

    @Test
    fun `timeline has ratings, re-ratings, watches, comments and the list add`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        val api = loggedIn(me)
        api.post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 6.0),
                "watch" to mapOf("at" to "2024-01-01T20:00:00Z", "precision" to "day"),
            ),
        )
        api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.5)))
        api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Tweede keer beter"))

        val events =
            api
                .get("/api/v1/titles/$film/timeline?group=$slug")
                .body
                .values()
                .toList()

        val kinds = events.map { it["kind"].asString() }.toSet()
        assertEquals(setOf("rating", "rerating", "watch", "comment", "added"), kinds)
        assertEquals(6.0, events.first { it["kind"].asString() == "rerating" }["previous"].asDouble())
    }
}
