package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompareIntegrationTest : IntegrationTest() {
    @Test
    fun `compare lists group mates by match and puts two people's films side by side`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val stranger = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val films = (1..22).map { fixtures.movie("Vergelijk $it", 2000 + it, 7.0, null, groupId) }
        val tip = fixtures.movie("Tip", 2020, 7.0, null, groupId)
        val offList = fixtures.movie("Niet op de lijst")
        val api = loggedIn(me)
        val kimApi = loggedIn(kim)
        films.forEachIndexed { i, film ->
            api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 4.0 + (i % 6))))
            kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 4.5 + (i % 6))))
        }
        api.post("/api/v1/titles/${films[0]}/log", mapOf("mode" to "edit", "rating" to mapOf("s" to 9.5)))
        kimApi.post("/api/v1/titles/$tip/log", mapOf("mode" to "new", "rating" to mapOf("s" to 9.0)))
        kimApi.post("/api/v1/titles/$offList/log", mapOf("mode" to "new", "rating" to mapOf("s" to 10.0)))

        val people = api.get("/api/v1/compare")
        val duo = api.get("/api/v1/compare/${kim.username}")
        val profile = api.get("/api/v1/users/${kim.username}/films")

        assertEquals(listOf(kim.id), people.body.values().map { it["user"]["id"].asLong() })
        assertEquals(22, people.body[0]["n"].asInt())
        assertTrue(duo.body["match"]["pct"].asInt() > 50, "$duo")
        assertEquals(films[0], duo.body["fights"][0]["title"]["id"].asLong())
        assertEquals(listOf(tip), duo.body["tips"].values().map { it["title"]["id"].asLong() })
        assertTrue(duo.body["milder"]["delta"].asDouble() < 0)
        assertEquals(duo.body["match"]["pct"].asInt(), profile.body["user"]["match"]["pct"].asInt())
        assertNull(api.get("/api/v1/users/${me.username}/films").body["user"].get("match"))
        assertEquals("compare_self", api.get("/api/v1/compare/${me.username}").body["reason"].asString())
        assertEquals(404, api.get("/api/v1/compare/${stranger.username}").status)
    }
}
