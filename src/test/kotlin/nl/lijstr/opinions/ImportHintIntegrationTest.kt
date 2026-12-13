package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImportHintIntegrationTest : IntegrationTest() {
    @Test
    fun `nog een cijfer shows the 2014 hint and its start score until you score`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Uit 2014", 2010, 7.0, null, groupId)
        db.execute(
            "insert into import_hint (user_id, title_id, source, hint, start_score) " +
                "values (${me.id}, $film, 'site_2014', '++', 8.0)",
        )
        val api = loggedIn(me)
        api.put("/api/v1/titles/$film/state", mapOf("a" to "yes"))

        val mine = api.get("/api/v1/titles/$film/me").body
        val open = api.get("/api/v1/groups/$slug/outstanding").body["noScore"]
        api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 8.5)))

        assertEquals("++", mine["hint"]["hint"].asString())
        assertEquals(8.0, mine["hint"]["startScore"].asDouble())
        assertEquals("site_2014", open[0]["hint"]["source"].asString())
        assertNull(api.get("/api/v1/titles/$film/me").body.get("hint"))
    }

    @Test
    fun `a 2014 show line is one card on the show and in Openstaand, not your progress`() {
        val both = setOf(Permission.MOVIES, Permission.SHOWS)
        val me = fixtures.user(permissions = both)
        val kim = fixtures.user(permissions = both)
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val show = fixtures.show("Uit 2014", listOf(3, 3, 3), 0, 0, "ended", groupId)
        db.execute(
            "insert into import_hint (user_id, title_id, source, hint, start_score, seen, progress, upto_season, " +
                "seasons, comment) values (${me.id}, ${show.id}, 'site_2014', '+', 6.4, 'yes', 'upto', 2, 3, 'Mooi')",
        )
        loggedIn(kim).put("/api/v1/titles/${show.id}/state", mapOf("a" to "yes"))
        val api = loggedIn(me)

        val page = api.get("/api/v1/shows/${show.id}").body["me"]
        val open = api.get("/api/v1/groups/$slug/outstanding").body["shows"]

        assertEquals("none", page["a"].asString())
        assertEquals(
            listOf("yes", "upto", "2", "3", "Mooi", "+"),
            listOf("seen", "progress", "upto", "seasons", "comment", "hint").map { page["hint"][it].asString() },
        )
        assertEquals("upto", open.values().single { it["id"].asLong() == show.id }["hint"]["progress"].asString())
    }
}
