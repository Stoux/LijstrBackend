package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class WatchlistIntegrationTest : IntegrationTest() {
    @Test
    fun `Wil zien with Verwacht, others only count on the group list`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val a = fixtures.movie("A", 2020, 7.0, null, groupId)
        val b = fixtures.movie("B", 2020, 7.0, null, groupId)
        val listed = fixtures.movie("Op de lijst", 2021, 8.0, null, groupId)
        val unlisted = fixtures.movie("Niet op de lijst", 2022, 6.0)
        val api = loggedIn(me)
        api.post("/api/v1/titles/$a/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))
        api.post("/api/v1/titles/$b/log", mapOf("mode" to "new", "rating" to mapOf("s" to 8.0)))
        val kimApi = loggedIn(kim)
        kimApi.post("/api/v1/titles/$a/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0)))
        kimApi.post("/api/v1/titles/$listed/log", mapOf("mode" to "new", "rating" to mapOf("s" to 9.0)))
        kimApi.post("/api/v1/titles/$unlisted/log", mapOf("mode" to "new", "rating" to mapOf("s" to 10.0)))
        api.put("/api/v1/titles/$unlisted/state", mapOf("w" to true))
        api.put("/api/v1/titles/$listed/state", mapOf("w" to true))

        val list = api.get("/api/v1/me/watchlist")

        assertEquals(200, list.status, "$list")
        val rows = list.body["rows"].values().toList()
        assertEquals(listOf(listed, unlisted), rows.map { it["id"].asLong() })
        // Mine: mean 7.0, offset 0. Kim's mean is 8.67 (all her scores), so the group says
        // 7.0 + 0.33 = 7.33; 0.7 × 7.33 + 0.3 × IMDb 8.0 = 7.53.
        assertEquals(7.5, rows[0]["expected"].asDouble())
        // Kim's 10 is off the list: IMDb + offset only.
        assertEquals(6.0, rows[1]["expected"].asDouble())
    }
}
