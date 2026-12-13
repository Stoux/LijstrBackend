package nl.lijstr.identity

import nl.lijstr.support.ApiClient
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminAuditIntegrationTest : IntegrationTest() {
    @Test
    fun `permission changes and deactivations are logged and undone`() {
        val admin = loggedIn(fixtures.admin())
        val kim = fixtures.user(permissions = setOf(Permission.MOVIES))

        admin.patch("/api/v1/admin/users/${kim.id}", mapOf("permissions" to listOf("movies", "shows")))
        val perms = entry(admin, "user", "user.permissions")
        val undone = admin.post("/api/v1/admin/audit/${perms["id"].asLong()}/undo")
        val again = admin.post("/api/v1/admin/audit/${perms["id"].asLong()}/undo")
        admin.patch("/api/v1/admin/users/${kim.id}", mapOf("deactivated" to true))
        val off = entry(admin, "user", "user.deactivate")
        val back = admin.post("/api/v1/admin/audit/${off["id"].asLong()}/undo")

        assertEquals(listOf("movies", "shows"), perms["after"]["permissions"].values().map { it.asString() })
        assertEquals(200, undone.status, "$undone")
        assertEquals(409, again.status)
        assertEquals(200, back.status, "$back")
        val user =
            admin
                .get("/api/v1/admin/users")
                .body
                .values()
                .first { it["id"].asLong() == kim.id }
        assertEquals(listOf("movies"), user["permissions"].values().map { it.asString() })
        assertFalse(user["deactivated"].asBoolean())
    }

    @Test
    fun `group settings, members, invites and hidden comments are logged`() {
        val adminUser = fixtures.admin()
        val admin = loggedIn(adminUser)
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(adminUser))
        val film = fixtures.movie("Logfilm")

        admin.patch("/api/v1/admin/groups/$groupId", mapOf("name" to "Nieuwe naam"))
        admin.put("/api/v1/admin/groups/$groupId/members/${kim.id}", null)
        admin.put("/api/v1/admin/groups/$groupId/members/${kim.id}", null)
        val invite = admin.post("/api/v1/admin/invites", mapOf("groupId" to groupId, "email" to "nieuw@lijstr.test"))
        admin.post("/api/v1/admin/invites/${invite.body["id"].asLong()}/revoke", null)
        val comment = loggedIn(kim).post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Hm"))
        admin.post("/api/v1/admin/comments/${comment.body["id"].asLong()}/hide", null)

        val group = entries(admin, "group").filter { it["target"]["id"].asLong() == groupId }
        assertEquals(
            "Nieuwe naam",
            group.first { it["action"].asString() == "group.settings" }["after"]["name"].asString(),
        )
        assertEquals(1, group.count { it["action"].asString() == "group.member.add" })
        val invites = entries(admin, "invite").filter { it["target"]["id"].asLong() == invite.body["id"].asLong() }
        assertEquals(setOf("invite.create", "invite.revoke"), invites.map { it["action"].asString() }.toSet())
        assertFalse(invites.toString().contains("nieuw@lijstr.test"))
        val hidden = entries(admin, "comment").filter { it["target"]["id"].asLong() == comment.body["id"].asLong() }
        assertEquals(listOf("comment.hide"), hidden.map { it["action"].asString() })
    }

    @Test
    fun `only an empty group can be deleted`() {
        val admin = loggedIn(fixtures.admin())
        val kim = fixtures.user()
        val (empty, _) = fixtures.group()
        val (used, _) = fixtures.group(members = arrayOf(kim))
        val (listed, _) = fixtures.group()
        db.execute("insert into list (owner_group_id, name, slug) values ($listed, 'Lijst', 'lijst-$listed')")
        admin.post("/api/v1/admin/invites", mapOf("groupId" to empty))

        val gone = admin.delete("/api/v1/admin/groups/$empty")
        val members = admin.delete("/api/v1/admin/groups/$used")
        val list = admin.delete("/api/v1/admin/groups/$listed")

        assertEquals(204, gone.status, "$gone")
        assertEquals(404, admin.delete("/api/v1/admin/groups/$empty").status)
        assertEquals("group_not_empty", members.body["reason"].asString())
        assertEquals("group_in_use", list.body["reason"].asString())
        assertTrue(
            entries(admin, "group").any {
                it["action"].asString() == "group.delete" &&
                    it["target"]["id"].asLong() == empty
            },
        )
    }

    private fun entries(
        api: ApiClient,
        area: String,
    ) = api
        .get("/api/v1/admin/audit?area=$area")
        .body["entries"]
        .values()
        .toList()

    private fun entry(
        api: ApiClient,
        area: String,
        action: String,
    ) = entries(api, area).first { it["action"].asString() == action }
}
