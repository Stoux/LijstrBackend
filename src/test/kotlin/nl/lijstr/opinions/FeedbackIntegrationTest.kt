package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeedbackIntegrationTest : IntegrationTest() {
    @Test
    fun `reactions on reviews and comments, mentions, edits and admin hiding`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val stranger = fixtures.user()
        val admin = fixtures.admin()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim, admin))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        val kimApi = loggedIn(kim)
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf("mode" to "new", "rating" to mapOf("s" to 8.0, "review" to "Mooi")),
        )
        val api = loggedIn(me)
        val ratingId = api.get("/api/v1/titles/$film?group=$slug").body["people"][0]["ratingId"].asLong()

        val onRating = api.put("/api/v1/ratings/$ratingId/reactions/🔥")
        api.put("/api/v1/ratings/$ratingId/reactions/🦄")
        val notEmoji = api.put("/api/v1/ratings/$ratingId/reactions/ok")
        val outsider = loggedIn(stranger).put("/api/v1/ratings/$ratingId/reactions/🔥")
        val comment =
            api.post(
                "/api/v1/titles/$film/comments",
                mapOf("bodyMd" to "@${kim.username} en @${stranger.username}: zag je dit?"),
            )
        val commentId = comment.body["id"].asLong()
        kimApi.put("/api/v1/comments/$commentId/reactions/😂")
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "edit",
                "rating" to mapOf("s" to 8.5, "review" to "Erg mooi"),
            ),
        )

        assertEquals(listOf("🔥"), onRating.body.values().map { it["emoji"].asString() })
        assertEquals(true, onRating.body[0]["mine"].asBoolean())
        assertEquals("invalid_emoji", notEmoji.body["reason"].asString())
        assertEquals(404, outsider.status)
        val kimEntry = api.get("/api/v1/titles/$film?group=$slug").body["people"][0]
        assertEquals(listOf("🔥", "🦄"), kimEntry["reactions"].values().map { it["emoji"].asString() })
        assertTrue(kimEntry["editedAt"].isString)
        val thread = api.get("/api/v1/titles/$film/comments?group=$slug").body[0]
        assertEquals(listOf(kim.id), thread["mentions"].values().map { it["id"].asLong() })
        assertEquals("😂", thread["reactions"][0]["emoji"].asString())

        assertEquals(403, api.post("/api/v1/admin/comments/$commentId/hide").status)
        assertEquals(204, loggedIn(admin).post("/api/v1/admin/comments/$commentId/hide").status)
        val hidden = api.get("/api/v1/titles/$film/comments?group=$slug").body[0]
        assertTrue(hidden["hidden"].asBoolean())
        assertNull(hidden.get("bodyMd"))
        assertTrue(loggedIn(admin).get("/api/v1/titles/$film/comments?group=$slug").body[0]["bodyMd"].isString)
        assertEquals(404, kimApi.put("/api/v1/comments/$commentId/reactions/🔥").status)
    }

    @Test
    fun `outsiders only see mentions of public profiles`() {
        val me = fixtures.user(profilePublic = true)
        val open = fixtures.user(profilePublic = true)
        val hidden = fixtures.user()
        val (groupId, slug) = fixtures.group(true, true, true, me, open, hidden)
        val film = fixtures.movie("Publieke film", 2020, 7.0, null, groupId)
        loggedIn(me).post(
            "/api/v1/titles/$film/comments",
            mapOf("bodyMd" to "@${open.username} en @${hidden.username}", "visibility" to "public"),
        )

        fun mentioned(api: nl.lijstr.support.ApiClient) =
            api
                .get("/api/v1/titles/$film/comments?group=$slug")
                .body[0]["mentions"]
                .values()
                .map { it["id"].asLong() }

        assertEquals(listOf(open.id), mentioned(client()))
        assertEquals(setOf(open.id, hidden.id), mentioned(loggedIn(me)).toSet())
    }

    @Test
    fun `only people who see your films can be mentioned on a film`() {
        val me = fixtures.user()
        val fan = fixtures.user()
        val noFilms = fixtures.user()
        val (groupId, slug) = fixtures.group(false, true, true, me, fan)
        // The only group they share has no films.
        fixtures.group(false, false, true, me, noFilms)
        val film = fixtures.movie("Alleen voor filmmensen", 2020, 7.0, null, groupId)
        loggedIn(me).post(
            "/api/v1/titles/$film/comments",
            mapOf("bodyMd" to "@${fan.username} en @${noFilms.username}", "visibility" to "members"),
        )
        val mentions =
            loggedIn(me)
                .get("/api/v1/titles/$film/comments?group=$slug")
                .body[0]["mentions"]
                .values()
                .map { it["id"].asLong() }
        assertEquals(listOf(fan.id), mentions)
    }

    @Test
    fun `met jou gezien is confirmed with their date or dismissed`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Samen gezien")
        val other = fixtures.movie("Ook samen")
        val kimApi = loggedIn(kim)
        val watch = mapOf("at" to "2026-11-01T20:00:00Z", "precision" to "day", "with" to listOf(me.id))
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "unchanged", "watch" to watch))
        kimApi.post("/api/v1/titles/$other/log", mapOf("mode" to "unchanged", "watch" to watch))
        val ids =
            db
                .fetch("select id, title_id from seen_suggestion where user_id = ${me.id}")
                .associate { it.get(1, Long::class.java) to it.get(0, Long::class.java) }
        val api = loggedIn(me)

        val confirmed = api.post("/api/v1/me/seen-suggestions/${ids.getValue(film)}/confirm")
        val dismissed = api.post("/api/v1/me/seen-suggestions/${ids.getValue(other)}/dismiss")

        assertEquals(200, confirmed.status, "$confirmed")
        assertEquals("yes", confirmed.body["a"].asString())
        assertEquals("day", confirmed.body["watches"][0]["precision"].asString())
        assertEquals(204, dismissed.status)
        assertEquals(404, api.post("/api/v1/me/seen-suggestions/${ids.getValue(film)}/confirm").status)
        assertEquals("none", api.get("/api/v1/titles/$other/me").body["a"].asString())
    }
}
