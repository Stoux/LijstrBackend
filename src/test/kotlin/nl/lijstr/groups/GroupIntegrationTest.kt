package nl.lijstr.groups

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class GroupIntegrationTest : IntegrationTest() {
    @Test
    fun `logged out, a public group is readable and a private one is a 404 like an unknown one`() {
        val shown = fixtures.user(displayName = "Open Profiel", profilePublic = true)
        val hidden = fixtures.user(displayName = "Dicht Profiel")
        val (_, publicSlug) = fixtures.group(public = true, members = arrayOf(shown, hidden))
        val (_, privateSlug) = fixtures.group(public = false, members = arrayOf(shown))
        val anonymous = client()

        val public = anonymous.get("/api/v1/groups/$publicSlug")
        val private = anonymous.get("/api/v1/groups/$privateSlug")
        val unknown = anonymous.get("/api/v1/groups/bestaat-niet")

        assertEquals(200, public.status)
        assertEquals("noindex", public.raw.getHeader("X-Robots-Tag"))
        assertEquals(listOf(shown.id), public.body["members"].values().map { it["id"].asLong() })
        assertEquals(404, private.status)
        assertEquals(404, unknown.status)
        assertEquals(private.body["errorCode"], unknown.body["errorCode"])
    }

    @Test
    fun `members see their private group with everyone in it`() {
        val me = fixtures.user(displayName = "Sanne de Boer")
        val other = fixtures.user(displayName = "Sanne Visser")
        val (_, slug) = fixtures.group(members = arrayOf(me, other))

        val group = loggedIn(me).get("/api/v1/groups/$slug")

        assertEquals(200, group.status)
        assertEquals(
            setOf("SdB", "SV"),
            group.body["members"]
                .values()
                .map { it["initials"].asString() }
                .toSet(),
        )
        assertEquals(404, loggedIn(fixtures.user()).get("/api/v1/groups/$slug").status)
    }

    @Test
    fun `admins create groups and manage members`() {
        val admin = loggedIn(fixtures.admin())
        val user = fixtures.user()
        val slug = "admin-groep-${System.nanoTime() % 100_000}"

        val created =
            admin.post(
                "/api/v1/admin/groups",
                mapOf(
                    "name" to "Filmclub",
                    "slug" to slug,
                    "showsEnabled" to false,
                ),
            )
        val id = created.body["id"].asLong()
        assertEquals(201, created.status, created.toString())
        assertEquals(false, created.body["showsEnabled"].asBoolean())

        assertEquals(
            listOf(
                user.id,
            ),
            admin.put("/api/v1/admin/groups/$id/members/${user.id}").body["members"].values().map {
                it["id"].asLong()
            },
        )
        assertEquals(slug, loggedIn(user).get("/api/v1/me").body["groups"][0]["slug"].asString())

        val updated = admin.patch("/api/v1/admin/groups/$id", mapOf("public" to true, "name" to "Filmclub Noord"))
        assertEquals("Filmclub Noord", updated.body["name"].asString())
        assertEquals(true, updated.body["public"].asBoolean())

        assertEquals(0, admin.delete("/api/v1/admin/groups/$id/members/${user.id}").body["members"].size())
        assertEquals(
            "slug_taken",
            admin.post("/api/v1/admin/groups", mapOf("name" to "Dubbel", "slug" to slug)).body["reason"].asString(),
        )
        assertEquals(404, admin.put("/api/v1/admin/groups/$id/members/999999").status)
        assertEquals(
            true,
            admin
                .get("/api/v1/admin/groups")
                .body
                .values()
                .any { it["id"].asLong() == id },
        )
    }

    @Test
    fun `only admins manage groups and users`() {
        val member = loggedIn(fixtures.user())

        assertEquals(403, member.get("/api/v1/admin/groups").status)
        assertEquals(403, member.get("/api/v1/admin/users").status)
        assertEquals(403, member.post("/api/v1/admin/groups", mapOf("name" to "X", "slug" to "x")).status)
        assertEquals(401, client().get("/api/v1/admin/groups").status)
    }

    @Test
    fun `admins create users and set permissions, but can't lock themselves out`() {
        val adminUser = fixtures.admin()
        val admin = loggedIn(adminUser)
        val name = "aangemaakt${System.nanoTime() % 100_000}"

        val created =
            admin.post(
                "/api/v1/admin/users",
                mapOf(
                    "username" to name,
                    "displayName" to "Nieuw Iemand",
                    "email" to "$name@lijstr.test",
                    "password" to "lang-genoeg",
                    "permissions" to listOf("movies"),
                ),
            )
        assertEquals(201, created.status, created.toString())
        val id = created.body["id"].asLong()
        // Unique among everyone in the (shared) test database, so only the first letter is certain.
        assertEquals('N', created.body["initials"].asString().first())

        val updated = admin.patch("/api/v1/admin/users/$id", mapOf("permissions" to listOf("movies", "shows")))
        assertEquals(listOf("movies", "shows"), updated.body["permissions"].values().map { it.asString() })
        assertEquals(200, client().login(name, "lang-genoeg").status)

        val self = admin.patch("/api/v1/admin/users/${adminUser.id}", mapOf("permissions" to listOf("movies")))
        assertEquals("self", self.body["reason"].asString())
        assertEquals(
            false,
            admin.patch("/api/v1/admin/users/$id", mapOf("deactivated" to false)).body["deactivated"].asBoolean(),
        )
    }
}
