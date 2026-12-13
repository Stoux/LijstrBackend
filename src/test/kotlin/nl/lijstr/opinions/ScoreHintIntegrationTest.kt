package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScoreHintIntegrationTest : IntegrationTest() {
    @Test
    fun `nog een cijfer shows the 2014 hint and its start score until you score`() {
        val me = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie("Uit 2014", 2010, 7.0, null, groupId)
        db.execute(
            "insert into score_hint (user_id, title_id, source, hint, start_score) " +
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
}
