package nl.lijstr.opinions

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ContentVisibilityIntegrationTest : IntegrationTest() {
    @Test
    fun `the author or an admin makes a review or comment members-only`() {
        val adminUser = fixtures.admin()
        val admin = loggedIn(adminUser)
        val kim = fixtures.user()
        val bo = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(adminUser, kim, bo))
        val film = fixtures.movie("Zichtfilm")
        val api = loggedIn(kim)
        api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0, "review" to "Eerst")))
        api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0, "review" to "Later")))
        val ratingId =
            db.fetchValue(
                "select max(id) from rating where user_id = ${kim.id} and title_id = $film",
            ) as Long
        val commentId = api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Hm")).body["id"].asLong()
        val members = mapOf("visibility" to "members")

        val byOther = loggedIn(bo).put("/api/v1/ratings/$ratingId/visibility", members)
        val byAuthor = api.put("/api/v1/ratings/$ratingId/visibility", members)
        val byAdmin = admin.put("/api/v1/comments/$commentId/visibility", members)
        val bad = api.put("/api/v1/comments/$commentId/visibility", mapOf("visibility" to "secret"))

        assertEquals(listOf(404, 204, 204, 400), listOf(byOther, byAuthor, byAdmin, bad).map { it.status })
        assertEquals(
            listOf("members", "members"),
            db.fetch("select visibility from rating where user_id = ${kim.id} and title_id = $film").map { it[0] },
        )
        assertEquals("members", db.fetchValue("select visibility from comment where id = $commentId"))
        val kimOnPage =
            admin
                .get("/api/v1/titles/$film?group=$slug")
                .body["people"]
                .values()
                .first { it["user"]["id"].asLong() == kim.id }
        assertEquals("members", kimOnPage["visibility"].asString())
        val audited =
            db.fetchValue(
                "select count(*) from audit_log where action like '%.visibility' " +
                    "and target_id in ($ratingId, $commentId)",
            )
        assertEquals(1, (audited as Number).toInt(), "only the admin's change is logged")
    }

    @Test
    fun `an admin makes a season review members-only, the show page says so`() {
        val adminUser = fixtures.admin()
        val kim = fixtures.user(permissions = setOf(Permission.MOVIES, Permission.SHOWS))
        val (groupId, slug) = fixtures.group(members = arrayOf(adminUser, kim))
        val show = fixtures.show("Zichtserie", listOf(2), 0, 0, "ended", groupId)
        val api = loggedIn(kim)
        api.post(
            "/api/v1/shows/${show.id}/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 7.0, "review" to "Serie"),
            ),
        )
        api.post(
            "/api/v1/shows/${show.id}/log",
            mapOf("season" to 1, "mode" to "new", "rating" to mapOf("s" to 8.0, "review" to "Seizoen")),
        )
        val admin = loggedIn(adminUser)

        fun kimOnPage() =
            admin
                .get("/api/v1/shows/${show.id}?group=$slug")
                .body["people"]
                .values()
                .first { it["user"]["id"].asLong() == kim.id }
        val seasonRating = kimOnPage()["seasons"].values().first()["ratingId"].asLong()

        assertEquals(
            204,
            admin.put("/api/v1/ratings/$seasonRating/visibility", mapOf("visibility" to "members")).status,
        )
        val after = kimOnPage()
        assertEquals("public", after["visibility"].asString())
        assertEquals("members", after["seasons"].values().first()["visibility"].asString())
    }
}
