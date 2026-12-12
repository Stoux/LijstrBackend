package nl.lijstr.integrations

import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.unauthorized
import nl.lijstr.platform.jooq.Tables.ACCOUNT_MAP
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.support.ApiClient
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionApiTest : IntegrationsTestBase() {
    @Test
    fun `only people with the integrations permission manage connections`() {
        val (_, mate) = household()
        assertEquals(403, loggedIn(mate).get("/api/v1/connections").status)
    }

    @Test
    fun `testing reports the server, or why it failed`() {
        val owner = loggedIn(household().first)
        stubJellyfinBasics(emptyList())
        val body = mapOf("kind" to "jellyfin", "baseUrl" to server.baseUrl(), "apiKey" to API_KEY)
        val test = owner.post("/api/v1/connections/test", body)
        assertEquals(200, test.status, test.toString())
        assertEquals("testserver", test.body["name"].asString())

        server.stubFor(get("/System/Info").atPriority(1).willReturn(unauthorized()))
        val bad = owner.post("/api/v1/connections/test", body)
        assertEquals(400, bad.status)
        assertEquals("connection_failed", bad.errorCode())
        assertEquals("401", bad.body["reason"].asString())
        assertEquals(400, owner.post("/api/v1/connections", body + ("name" to "x")).status)
    }

    @Test
    fun `saving encrypts the key and hands out a webhook url once`() {
        val owner = loggedIn(household().first)
        stubJellyfinBasics(emptyList())
        val body =
            mapOf(
                "kind" to "jellyfin",
                "name" to "Thuisserver",
                "baseUrl" to server.baseUrl() + "/",
                "apiKey" to API_KEY,
            )
        val created = owner.post("/api/v1/connections", body)
        assertEquals(201, created.status, created.toString())
        val id = created.body["connection"]["id"].asLong()
        assertTrue(created.body["webhookUrl"].asString().startsWith("https://lijstr.test/api/v1/webhooks/"))
        assertEquals(server.baseUrl(), created.body["connection"]["baseUrl"].asString())
        assertEquals("jf-server-1", created.body["connection"]["settings"]["serverId"].asString())
        val stored = db.selectFrom(CONNECTION).where(CONNECTION.ID.eq(id)).fetchSingle()
        assertFalse(String(stored.apiKeyEnc!!).contains(API_KEY))
        assertEquals(32, stored.webhookTokenHash!!.size)
        assertFalse(
            owner
                .get("/api/v1/connections/$id")
                .raw.contentAsString
                .contains(API_KEY),
        )
    }

    @Test
    fun `accounts are suggested by name and confirmed, changed or rejected by the owner`() {
        val (ownerUser, mate) = household()
        val owner = loggedIn(ownerUser)
        stubJellyfinBasics(listOf("u1" to "kasper", "u2" to "Gast"))
        val id = created(owner)

        val accounts = owner.get("/api/v1/connections/$id/accounts").body.values()
        assertEquals(mate.id, accounts.first { it["serverUserId"].asString() == "u1" }["user"]["id"].asLong())
        assertEquals("suggested", accounts.first { it["serverUserId"].asString() == "u1" }["state"].asString())
        assertTrue(accounts.first { it["serverUserId"].asString() == "u2" }["user"].isNull)

        val confirmed = owner.putJson("/api/v1/connections/$id/accounts/u1", mapping(mate.id, "confirmed"))
        assertEquals(
            "confirmed",
            confirmed.body
                .values()
                .first { it["serverUserId"].asString() == "u1" }["state"]
                .asString(),
        )
        assertEquals(
            1,
            db.fetchCount(
                nl.lijstr.platform.jooq.Tables.AUDIT_LOG,
                nl.lijstr.platform.jooq.Tables.AUDIT_LOG.ACTION
                    .eq("account.confirmed")
                    .and(
                        nl.lijstr.platform.jooq.Tables.AUDIT_LOG.TARGET_ID
                            .eq(id),
                    ),
            ),
        )
        // A fresh pull keeps it; confirming the same person on another account moves them.
        owner.get("/api/v1/connections/$id/accounts")
        owner.putJson("/api/v1/connections/$id/accounts/u2", mapping(mate.id, "confirmed"))
        assertEquals(listOf("suggested", "confirmed"), states(ownerUser.id))

        val outsider = fixtures.user("Buiten Staander")
        assertEquals(
            400,
            owner.putJson("/api/v1/connections/$id/accounts/u1", mapping(outsider.id, "confirmed")).status,
        )
        owner.putJson("/api/v1/connections/$id/accounts/u1", mapping(null, "rejected"))
        assertEquals(listOf("rejected", "confirmed"), states(ownerUser.id))
        assertEquals(404, owner.putJson("/api/v1/connections/$id/accounts/nope", mapping(mate.id, "suggested")).status)
    }

    @Test
    fun `access is only for people from the owner's groups`() {
        val (ownerUser, mate) = household()
        val owner = loggedIn(ownerUser)
        stubJellyfinBasics(emptyList())
        val id = created(owner)
        val outsider = fixtures.user("Buiten Staander")

        val access = owner.putJson("/api/v1/connections/$id/access", mapOf("userIds" to listOf(mate.id, ownerUser.id)))
        assertEquals(listOf(mate.id), ids(access))
        assertEquals(
            400,
            owner.putJson("/api/v1/connections/$id/access", mapOf("userIds" to listOf(outsider.id))).status,
        )
        assertEquals(listOf(mate.id), ids(owner.get("/api/v1/connections/$id/access")))
        assertEquals(setOf(ownerUser.id, mate.id), ids(owner.get("/api/v1/connections/candidates")).toSet())
    }

    @Test
    fun `edit page updates, retests, regenerates the webhook and deletes`() {
        val (ownerUser, mate) = household()
        val owner = loggedIn(ownerUser)
        val (id, token) = jellyfin(owner, mate)

        val renamed = owner.patch("/api/v1/connections/$id", mapOf("name" to "Zolder", "autoLog" to true))
        assertEquals("Zolder", renamed.body["name"].asString())
        assertTrue(renamed.body["autoLog"].asBoolean())
        assertEquals(200, owner.post("/api/v1/connections/$id/test").status)
        val newKey = owner.patch("/api/v1/connections/$id", mapOf("apiKey" to API_KEY))
        assertEquals(200, newKey.status, newKey.toString())
        assertEquals("jf-server-1", newKey.body["settings"]["serverId"].asString())

        val fresh =
            owner
                .post("/api/v1/connections/$id/webhook")
                .body["url"]
                .asString()
                .substringAfterLast('/')
        assertFalse(fresh == token)
        assertEquals(404, client().post("/api/v1/webhooks/$token", "{}", csrf = false).status)
        assertEquals(204, client().post("/api/v1/webhooks/$fresh", "{}", csrf = false).status)
        assertFalse(owner.get("/api/v1/connections/$id").body["lastEventAt"].isNull)

        // Someone else's connection is invisible.
        assertEquals(404, loggedIn(household().first).get("/api/v1/connections/$id").status)

        assertEquals(1, owner.get("/api/v1/connections").body.size())
        assertEquals(204, owner.delete("/api/v1/connections/$id").status)
        assertEquals(0, owner.get("/api/v1/connections").body.size())
    }

    private fun created(owner: ApiClient): Long = connect(owner, "jellyfin").first

    private fun mapping(
        userId: Long?,
        state: String,
    ) = mapOf("userId" to userId, "state" to state)

    private fun states(ownerId: Long): List<String> =
        db
            .select(ACCOUNT_MAP.STATE)
            .from(ACCOUNT_MAP)
            .where(ACCOUNT_MAP.OWNER_ID.eq(ownerId))
            .orderBy(ACCOUNT_MAP.SERVER_USER_ID)
            .fetch(ACCOUNT_MAP.STATE)
            .filterNotNull()
}
