package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MyTitleIntegrationTest : IntegrationTest() {
    @Test
    fun `a dated watch without its date is refused, not stored undated`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()

        val log =
            me.post(
                "/api/v1/titles/$film/log",
                mapOf(
                    "mode" to "unchanged",
                    "watch" to mapOf("precision" to "exact"),
                ),
            )
        val undated =
            me.post(
                "/api/v1/titles/$film/log",
                mapOf(
                    "mode" to "unchanged",
                    "watch" to mapOf("precision" to "none"),
                ),
            )
        val watchId = undated.body["watches"][0]["id"].asLong()
        val patch = me.patch("/api/v1/watches/$watchId", mapOf("precision" to "month"))

        assertEquals(400, log.status)
        assertEquals("validation_failed", log.errorCode())
        assertEquals("watch.at", log.body["fieldErrors"][0]["field"].asString())
        assertEquals("at", patch.body["fieldErrors"][0]["field"].asString())
        assertEquals(1, me.get("/api/v1/titles/$film/me").body["watches"].size())
    }

    @Test
    fun `answering yes logs an undated watch and clears wil zien`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()

        me.put("/api/v1/titles/$film/state", mapOf("w" to true))
        val seen = me.put("/api/v1/titles/$film/state", mapOf("a" to "yes"))

        assertEquals(200, seen.status, "$seen")
        assertEquals("yes", seen.body["a"].asString())
        assertEquals(false, seen.body["w"].asBoolean())
        assertEquals("none", seen.body["watches"][0]["precision"].asString())
        assertNotNull(seen.body["undo"].asString())

        val notSeen = me.put("/api/v1/titles/$film/state", mapOf("a" to "no"))
        assertEquals(0, notSeen.body["watches"].size())
    }

    @Test
    fun `a new rating keeps the old one as earlier, edit fixes it in place`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()

        me.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.4, "review" to "Prima")))
        me.post("/api/v1/titles/$film/log", mapOf("mode" to "edit", "rating" to mapOf("s" to 7.6, "review" to "Prima")))
        val rewatch =
            me.post(
                "/api/v1/titles/$film/log",
                mapOf(
                    "mode" to "new",
                    "rating" to mapOf("s" to 9.1),
                    "watch" to mapOf("at" to "2026-12-01T20:00:00+01:00", "precision" to "day"),
                ),
            )

        assertEquals(200, rewatch.status, "$rewatch")
        assertEquals(9.1, rewatch.body["rating"]["s"].asDouble())
        assertEquals(listOf(7.6), rewatch.body["earlier"].values().map { it["s"].asDouble() })
        assertEquals("yes", rewatch.body["a"].asString())
        assertEquals(listOf("day", "none"), rewatch.body["watches"].values().map { it["precision"].asString() })
    }

    @Test
    fun `undo puts answer, rating and watches back`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()
        me.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))

        val rewatch =
            me.post(
                "/api/v1/titles/$film/log",
                mapOf("mode" to "new", "rating" to mapOf("s" to 8.0), "watch" to mapOf("precision" to "none")),
            )
        val undone = me.post("/api/v1/undo/${rewatch.body["undo"].asString()}")

        assertEquals(200, undone.status, "$undone")
        assertEquals(6.0, undone.body["rating"]["s"].asDouble())
        assertEquals(0, undone.body["earlier"].size())
        assertEquals(1, undone.body["watches"].size())
        assertEquals(404, me.post("/api/v1/undo/${rewatch.body["undo"].asString()}").status)
    }

    @Test
    fun `undo of a first answer removes the state`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()

        val answered = me.put("/api/v1/titles/$film/state", mapOf("a" to "unsure"))
        val undone = me.post("/api/v1/undo/${answered.body["undo"].asString()}")

        assertEquals("none", undone.body["a"].asString())
        assertEquals(404, loggedIn(fixtures.user()).post("/api/v1/undo/${answered.body["undo"].asString()}").status)
    }

    @Test
    fun `laat maar, then a score clears it`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()
        me.put("/api/v1/titles/$film/state", mapOf("a" to "yes", "noScoreOk" to true))

        val scored = me.post("/api/v1/titles/$film/log", mapOf("mode" to "edit", "rating" to mapOf("s" to 7.0)))
        val cleared = me.post("/api/v1/titles/$film/log", mapOf("mode" to "edit", "rating" to mapOf<String, Any>()))

        assertEquals(false, scored.body["noScoreOk"].asBoolean())
        assertTrue(cleared.body["rating"].isNull || cleared.body["rating"].isMissingNode)
        assertEquals("yes", cleared.body["a"].asString())
    }

    @Test
    fun `watched with someone leaves them a suggestion, strangers can't be tagged`() {
        val me = fixtures.user()
        val friend = fixtures.user()
        val stranger = fixtures.user()
        fixtures.group(members = arrayOf(me, friend))
        val film = fixtures.movie()
        val api = loggedIn(me)

        val logged =
            api.post(
                "/api/v1/titles/$film/log",
                mapOf("mode" to "unchanged", "watch" to mapOf("precision" to "none", "with" to listOf(friend.id))),
            )
        val bad =
            api.post(
                "/api/v1/titles/$film/log",
                mapOf("mode" to "unchanged", "watch" to mapOf("precision" to "none", "with" to listOf(stranger.id))),
            )

        assertEquals(friend.id, logged.body["watches"][0]["with"][0]["id"].asLong())
        assertEquals(1, fixtures.suggestions(friend.id, film))
        assertEquals("unknown_with", bad.body["reason"].asString())
    }

    @Test
    fun `watches can be changed and removed, only your own`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()
        val logged =
            me.post(
                "/api/v1/titles/$film/log",
                mapOf(
                    "mode" to "unchanged",
                    "watch" to mapOf("precision" to "none"),
                ),
            )
        val watchId = logged.body["watches"][0]["id"].asLong()

        val changed =
            me.patch(
                "/api/v1/watches/$watchId",
                mapOf(
                    "at" to "2025-06-01T12:00:00Z",
                    "precision" to "month",
                    "partial" to true,
                ),
            )
        val other = loggedIn(fixtures.user()).delete("/api/v1/watches/$watchId")
        val removed = me.delete("/api/v1/watches/$watchId")

        assertEquals("month", changed.body["watches"][0]["precision"].asString())
        assertEquals(true, changed.body["watches"][0]["partial"].asBoolean())
        assertEquals(404, other.status)
        assertEquals(0, removed.body["watches"].size())
    }

    @Test
    fun `bad input`() {
        val me = loggedIn(fixtures.user())
        val film = fixtures.movie()

        assertEquals(
            "invalid_score",
            me
                .post(
                    "/api/v1/titles/$film/log",
                    mapOf(
                        "mode" to "new",
                        "rating" to mapOf("s" to 10.5),
                    ),
                ).reason(),
        )
        assertEquals(
            "invalid_score",
            me
                .post(
                    "/api/v1/titles/$film/log",
                    mapOf(
                        "mode" to "new",
                        "rating" to mapOf("s" to 7.45),
                    ),
                ).reason(),
        )
        assertEquals("empty_log", me.post("/api/v1/titles/$film/log", mapOf("mode" to "unchanged")).reason())
        assertEquals(404, me.get("/api/v1/titles/999999999/me").status)
        assertEquals(401, client().init().get("/api/v1/titles/$film/me").status)
    }

    private fun nl.lijstr.support.ApiClient.Response.reason() = body["reason"]?.asString()
}
