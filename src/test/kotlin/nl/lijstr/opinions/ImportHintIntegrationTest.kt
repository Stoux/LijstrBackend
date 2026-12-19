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

    @Test
    fun `openstaand lists the series someone saw in 2014, until they or you answer`() {
        val both = setOf(Permission.MOVIES, Permission.SHOWS)
        val me = fixtures.user(permissions = both)
        val kim = fixtures.user(permissions = both)
        val gone = fixtures.user(permissions = both)
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))

        fun show(
            name: String,
            vararg lines: Pair<Long, String>,
        ) = fixtures.show(name, listOf(3), 0, 0, "ended", groupId).id.also { id ->
            lines.forEach { (user, seen) ->
                db.execute(
                    "insert into import_hint (user_id, title_id, source, seen) " +
                        "values ($user, $id, 'site_2014', '$seen')",
                )
            }
        }
        val both2014 = show("Allebei", me.id to "yes", kim.id to "yes")
        val onlyMe = show("Alleen ik", me.id to "yes", kim.id to "no")
        val kimChanged = show("Toch niet", kim.id to "yes")
        val answered = show("Al ingevuld", me.id to "yes", kim.id to "yes")
        show("Niemand", me.id to "no", kim.id to "no")
        show("Oud-lid", gone.id to "yes")
        loggedIn(kim).put("/api/v1/titles/$kimChanged/state", mapOf("a" to "no"))
        val api = loggedIn(me)
        api.put("/api/v1/titles/$answered/state", mapOf("a" to "unsure"))

        val open = api.get("/api/v1/groups/$slug/outstanding").body["shows"]

        assertEquals(
            listOf(both2014 to 1, onlyMe to 0),
            open.values().map { it["id"].asLong() to it["seenBy"].asInt() },
        )
    }
}
