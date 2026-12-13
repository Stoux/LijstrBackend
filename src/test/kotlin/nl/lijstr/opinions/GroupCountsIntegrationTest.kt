package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class GroupCountsIntegrationTest : IntegrationTest() {
    @Test
    fun `a group page counts members, films with and without scores, and shows`() {
        val me = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val kim = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val scored = fixtures.movie("Gescoord", 2020, 7.0, null, groupId)
        fixtures.movie("Open", 2020, 7.0, null, groupId)
        fixtures.show("Groepserie", listOf(2), 0, 0, "ended", groupId)
        loggedIn(kim).post("/api/v1/titles/$scored/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0)))

        val counts = loggedIn(me).get("/api/v1/groups/$slug/counts").body

        assertEquals(2, counts["members"].asInt())
        assertEquals(2, counts["films"].asInt())
        assertEquals(1, counts["filmsScored"].asInt())
        assertEquals(1, counts["shows"].asInt())
        assertEquals(404, client().get("/api/v1/groups/$slug/counts").status)
    }

    @Test
    fun `openstaand lists the group's shows you haven't answered that others have seen`() {
        val me = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val kim = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val seen = fixtures.show("Gezien door Kim", listOf(2), 0, 0, "ended", groupId)
        fixtures.show("Niemand", listOf(2), 0, 0, "ended", groupId)
        fixtures.movie("Film", 2020, 7.0, null, groupId)
        loggedIn(kim).put("/api/v1/titles/${seen.id}/state", mapOf("a" to "yes"))

        val shows = loggedIn(me).get("/api/v1/groups/$slug/outstanding").body["shows"]

        assertEquals(listOf(seen.id), shows.values().map { it["id"].asLong() })
        assertEquals(1, shows[0]["seenBy"].asInt())
        assertEquals(false, shows[0]["playback"].asBoolean())
    }
}
