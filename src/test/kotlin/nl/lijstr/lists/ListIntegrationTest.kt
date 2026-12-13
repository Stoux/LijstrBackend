package nl.lijstr.lists

import nl.lijstr.identity.Permission
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListIntegrationTest : IntegrationTest() {
    @Test
    fun `own lists are created, filled, reordered and read by co-members only`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        fixtures.group(members = arrayOf(me, kim))
        val a = fixtures.movie("A")
        val b = fixtures.movie("B")
        val c = fixtures.movie("C")
        val api = loggedIn(me)

        val created = api.post("/api/v1/lists", mapOf("name" to "Halloween-marathon", "description" to "Eng"))
        val id = created.body["list"]["id"].asLong()
        listOf(a, b, c).forEach { api.post("/api/v1/lists/$id/items", mapOf("titleId" to it)) }
        api.put("/api/v1/lists/$id/order", mapOf("titleIds" to listOf(c, a)))
        api.patch("/api/v1/lists/$id/items/$a", mapOf("note" to "Traditie"))
        val second = api.post("/api/v1/lists", mapOf("name" to "Halloween marathon"))

        val read = loggedIn(kim).get("/api/v1/lists/$id")
        val stranger = loggedIn(fixtures.user()).get("/api/v1/lists/$id")
        val kimEdit = loggedIn(kim).post("/api/v1/lists/$id/items", mapOf("titleId" to a))

        assertEquals(201, created.status, "$created")
        assertEquals("halloween-marathon", created.body["list"]["slug"].asString())
        assertEquals("halloween-marathon-2", second.body["list"]["slug"].asString())
        assertEquals(listOf(c, a, b), read.body["items"].values().map { it["id"].asLong() })
        assertEquals("Traditie", read.body["items"][1]["note"].asString())
        assertEquals(me.id, read.body["items"][0]["addedBy"]["id"].asLong())
        assertEquals(false, read.body["canEdit"].asBoolean())
        assertEquals(3, read.body["list"]["count"].asInt())
        assertEquals(404, stranger.status)
        assertEquals(403, kimEdit.status)
        assertEquals(2, api.get("/api/v1/lists").body["mine"].size())
    }

    @Test
    fun `any member edits a group list, deleting one takes an admin`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val admin = fixtures.admin()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim, admin))
        val film = fixtures.movie()
        val api = loggedIn(me)

        val created = api.post("/api/v1/lists", mapOf("name" to "Villeneuve", "group" to slug))
        val id = created.body["list"]["id"].asLong()
        val added = loggedIn(kim).post("/api/v1/lists/$id/items", mapOf("titleId" to film))
        val renamed = loggedIn(kim).patch("/api/v1/lists/$id", mapOf("name" to "Denis Villeneuve"))
        val memberDelete = api.delete("/api/v1/lists/$id")
        val overview = loggedIn(kim).get("/api/v1/lists")
        val adminDelete = loggedIn(admin).delete("/api/v1/lists/$id")

        assertEquals(slug, created.body["list"]["owner"]["group"]["slug"].asString())
        assertEquals(kim.id, added.body["items"][0]["addedBy"]["id"].asLong())
        assertEquals(true, added.body["canEdit"].asBoolean())
        assertEquals("Denis Villeneuve", renamed.body["list"]["name"].asString())
        assertEquals(403, memberDelete.status)
        assertEquals(listOf(id), overview.body["groups"].values().map { it["id"].asLong() })
        assertEquals(204, adminDelete.status)
        assertEquals(404, api.get("/api/v1/lists/$id").status)
        assertEquals(404, loggedIn(fixtures.user()).post("/api/v1/lists", mapOf("name" to "X", "group" to slug)).status)
    }

    @Test
    fun `the title page says which of your lists hold the title`() {
        val me = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(me))
        val film = fixtures.movie()
        val api = loggedIn(me)
        val own = api.post("/api/v1/lists", mapOf("name" to "Aaa eigen")).body["list"]["id"].asLong()
        val group =
            api
                .post(
                    "/api/v1/lists",
                    mapOf("name" to "Groepslijst", "group" to slug),
                ).body["list"]["id"]
                .asLong()
        api.post("/api/v1/lists/$own/items", mapOf("titleId" to film))
        loggedIn(fixtures.user()).post("/api/v1/lists", mapOf("name" to "Van een ander"))

        val page = api.get("/api/v1/titles/$film")

        val lists = page.body["myLists"].values().toList()
        assertEquals(listOf(own, group), lists.map { it["id"].asLong() })
        assertEquals(listOf(true, false), lists.map { it["onList"].asBoolean() })
        assertEquals(slug, lists[1]["group"]["slug"].asString())
        assertEquals(0, client().get("/api/v1/titles/$film").body["myLists"].size())
    }

    @Test
    fun `the show page says which of your lists hold the show`() {
        val me = fixtures.user(permissions = setOf(Permission.SHOWS))
        val show = fixtures.show("Lijstserie")
        val api = loggedIn(me)
        val own = api.post("/api/v1/lists", mapOf("name" to "Series")).body["list"]["id"].asLong()
        api.post("/api/v1/lists/$own/items", mapOf("titleId" to show.id))

        val lists =
            api
                .get("/api/v1/shows/${show.id}")
                .body["myLists"]
                .values()
                .toList()

        assertEquals(listOf(own), lists.map { it["id"].asLong() })
        assertTrue(lists[0]["onList"].asBoolean())
        assertEquals("show", api.get("/api/v1/lists/$own").body["items"][0]["kind"].asString())
    }

    @Test
    fun `a profile shows someone's own lists to people who share a group with them`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val stranger = fixtures.user()
        fixtures.group(members = arrayOf(me, kim))
        val own = loggedIn(kim).post("/api/v1/lists", mapOf("name" to "Kims lijst")).body["list"]["id"].asLong()

        val seen = loggedIn(me).get("/api/v1/users/${kim.username}/lists").body
        val unseen = loggedIn(stranger).get("/api/v1/users/${kim.username}/lists").body

        assertEquals(listOf(own), seen.values().map { it["id"].asLong() })
        assertEquals(0, unseen.size())
        assertEquals(401, client().get("/api/v1/users/${kim.username}/lists").status)
    }
}
