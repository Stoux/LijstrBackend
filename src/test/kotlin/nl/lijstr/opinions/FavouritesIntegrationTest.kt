package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class FavouritesIntegrationTest : IntegrationTest() {
    @Test
    fun `picked favourites come first, their best scores fill the rest`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val stranger = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val films = (1..5).map { fixtures.movie("Favoriet $it", 2020, 7.0, null, groupId) }
        val api = loggedIn(me)
        films.forEachIndexed { i, film ->
            api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 5.0 + i)))
        }

        val auto = api.get("/api/v1/users/${me.username}/favourites").body
        val saved = api.put("/api/v1/me/favourites", mapOf("titleIds" to listOf(films[0])))
        val tooMany = api.put("/api/v1/me/favourites", mapOf("titleIds" to films))
        val unknown = api.put("/api/v1/me/favourites", mapOf("titleIds" to listOf(Long.MAX_VALUE)))
        val asKim = loggedIn(kim).get("/api/v1/users/${me.username}/favourites").body

        assertEquals(films.reversed().take(4), auto.values().map { it["id"].asLong() })
        assertEquals(listOf(films[0], films[4], films[3], films[2]), saved.body.values().map { it["id"].asLong() })
        assertEquals(listOf(true, false, false, false), saved.body.values().map { it["picked"].asBoolean() })
        assertEquals(saved.body, asKim)
        assertEquals("validation_failed", tooMany.errorCode())
        assertEquals("unknown_title", unknown.body["reason"].asString())
        assertEquals(404, loggedIn(stranger).get("/api/v1/users/${me.username}/favourites").status)
    }
}
