package nl.lijstr.integrations

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.serverError
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import nl.lijstr.integrations.jobs.WebhookRetention
import nl.lijstr.integrations.library.LibrarySync
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.LIBRARY_ITEM
import nl.lijstr.platform.jooq.Tables.WEBHOOK_EVENT
import nl.lijstr.support.ApiClient
import org.jooq.JSONB
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryAndRequestTest : IntegrationsTestBase() {
    @Autowired
    lateinit var library: ServerLibrary

    @Autowired
    lateinit var sync: LibrarySync

    @Autowired
    lateinit var retention: WebhookRetention

    private fun stubLibrary(vararg items: String) {
        server.stubFor(
            get(urlPathEqualTo("/Items"))
                .withQueryParam("IncludeItemTypes", equalTo("Movie,Series"))
                .willReturn(okJson(items.joinToString(",", """{"Items":[""", "]}"))),
        )
    }

    @Test
    fun `library sync fills the badge for people with access`() {
        val (ownerUser, mateUser) = household()
        val owner = loggedIn(ownerUser)
        val (connectionId, _) = jellyfin(owner, mateUser)
        val (movieId, movieTmdb) = movie()
        val (showId, showTmdb, _) = show()
        val (imdbOnlyId, imdbOnlyTmdb) = movie()
        val (absentId, _) = movie()
        stubLibrary(
            """{"Id":"m1","Type":"Movie","ProviderIds":{"Tmdb":"$movieTmdb"},"DateCreated":"2026-11-01T10:00:00Z"}""",
            """{"Id":"s1","Type":"Series","ProviderIds":{"Tmdb":"$showTmdb"}}""",
            """{"Id":"m2","Type":"Movie","ProviderIds":{"Imdb":"tt$imdbOnlyTmdb"}}""",
            """{"Id":"home","Type":"Movie","ProviderIds":{}}""",
        )
        val res = owner.post("/api/v1/connections/$connectionId/sync")
        assertEquals(200, res.status, res.toString())
        assertEquals(3, owner.get("/api/v1/connections/$connectionId").body["libraryItems"].asInt())

        val titles = listOf(movieId, showId, imdbOnlyId, absentId)
        val forMate = library.serverAvailability(titles, mateUser.id)
        assertEquals(setOf(movieId, showId, imdbOnlyId), forMate.keys)
        val copy = forMate.getValue(movieId).single()
        assertEquals("Thuisserver", copy.connectionName)
        assertEquals(ownerUser.id, copy.ownerId)
        assertEquals("${server.baseUrl()}/web/#/details?id=m1&serverId=jf-server-1", copy.link)
        assertEquals(forMate.keys, library.serverAvailability(titles, ownerUser.id).keys)
        assertEquals(emptyMap(), library.serverAvailability(titles, fixtures.user("Buiten Staander").id))
        assertEquals(emptyMap(), library.serverAvailability(emptyList(), mateUser.id))
    }

    @Test
    fun `a new connection scans its library straight away`() {
        val (ownerUser, mateUser) = household()
        val (movieId, movieTmdb) = movie()
        stubLibrary("""{"Id":"m1","Type":"Movie","ProviderIds":{"Tmdb":"$movieTmdb"}}""")

        val (connectionId, _) = jellyfin(loggedIn(ownerUser), mateUser)

        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (library.serverAvailability(listOf(movieId), mateUser.id).isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(50)
        }
        assertEquals(setOf(movieId), library.serverAvailability(listOf(movieId), mateUser.id).keys)
        assertTrue(loggedIn(ownerUser).get("/api/v1/connections/$connectionId").body["lastSyncAt"].isString)
    }

    @Test
    fun `webhook additions come in at once, the nightly scan drops what's gone`() {
        val (ownerUser, mateUser) = household()
        val owner = loggedIn(ownerUser)
        val (connectionId, token) = jellyfin(owner, mateUser)
        val (keptId, keptTmdb) = movie()
        val (newId, newTmdb) = movie()
        val added = """{"NotificationType":"ItemAdded","ItemType":"Movie","ItemId":"m9","Provider_tmdb":"$newTmdb"}"""
        assertEquals(204, client().post("/api/v1/webhooks/$token", added, csrf = false).status)
        assertTrue(newId in library.serverAvailability(listOf(newId), mateUser.id))

        stubLibrary("""{"Id":"m1","Type":"Movie","ProviderIds":{"Tmdb":"$keptTmdb"}}""")
        sync.syncAll()
        assertEquals(setOf(keptId), library.serverAvailability(listOf(keptId, newId), mateUser.id).keys)
        assertTrue(
            db
                .selectFrom(CONNECTION)
                .where(CONNECTION.ID.eq(connectionId))
                .fetchSingle()
                .lastSyncAt != null,
        )

        // An unreachable server keeps its library and fails the manual sync.
        server.stubFor(get(urlPathEqualTo("/Items")).atPriority(1).willReturn(serverError()))
        assertEquals("connection_failed", owner.post("/api/v1/connections/$connectionId/sync").errorCode())
        assertEquals(1, db.fetchCount(LIBRARY_ITEM, LIBRARY_ITEM.CONNECTION_ID.eq(connectionId)))
    }

    @Test
    fun `plex library sync reads every movie and show section`() {
        val (ownerUser, mateUser) = household()
        val owner = loggedIn(ownerUser)
        val identity = """{"MediaContainer":{"machineIdentifier":"plexmachine0001","friendlyName":"testplex"}}"""
        server.stubFor(get("/").willReturn(okJson(identity)))
        val (id, _) = connect(owner, "plex")
        owner.putJson("/api/v1/connections/$id/access", mapOf("userIds" to listOf(mateUser.id)))
        val (movieId, movieTmdb) = movie()
        val sections = """[{"key":"1","type":"movie"},{"key":"2","type":"show"},{"key":"3","type":"artist"}]"""
        server.stubFor(get("/library/sections").willReturn(okJson("""{"MediaContainer":{"Directory":$sections}}""")))
        val movies = """[{"ratingKey":"5001","type":"movie","addedAt":1765000000,"Guid":[{"id":"tmdb://$movieTmdb"}]}]
        """
        server.stubFor(
            get(
                urlPathEqualTo("/library/sections/1/all"),
            ).willReturn(okJson("""{"MediaContainer":{"Metadata":$movies}}""")),
        )
        server.stubFor(
            get(urlPathEqualTo("/library/sections/2/all")).willReturn(okJson("""{"MediaContainer":{"Metadata":[]}}""")),
        )
        assertEquals(1, owner.post("/api/v1/connections/$id/sync").body["items"].asInt())
        val copy = library.serverAvailability(listOf(movieId), mateUser.id).getValue(movieId).single()
        val key = "%2Flibrary%2Fmetadata%2F5001"
        assertEquals("https://app.plex.tv/desktop/#!/server/plexmachine0001/details?key=$key", copy.link)
        assertEquals("plex", copy.kind)
    }

    @Test
    fun `seerr hands out its radarr profiles and folders for the defaults`() {
        val owner = loggedIn(household().first)
        val id = seerr(owner)
        val targets = owner.get("/api/v1/connections/$id/seerr-targets").body
        assertEquals(4, targets[0]["profiles"][0]["id"].asInt())
        assertEquals("/movies", targets[0]["rootFolders"][0].asString())
        assertEquals(true, targets[0]["isDefault"].asBoolean())
        assertEquals(400, owner.post("/api/v1/connections/$id/webhook").status)
        assertEquals(400, owner.post("/api/v1/connections/$id/sync").status)
    }

    @Test
    fun `seerr requests go out as the linked seerr user with the owner's defaults`() {
        val (ownerUser, mateUser) = household()
        val owner = loggedIn(ownerUser)
        val id = seerr(owner)
        val defaults = mapOf("movieDefaults" to mapOf("serverId" to 0, "profileId" to 4, "rootFolder" to "/movies"))
        assertEquals(200, owner.patch("/api/v1/connections/$id", mapOf("settings" to defaults)).status)
        owner.putJson("/api/v1/connections/$id/access", mapOf("userIds" to listOf(mateUser.id)))

        val mate = loggedIn(mateUser)
        val (movieId, movieTmdb) = movie()
        assertEquals(false, mate.get("/api/v1/me/request-targets").body[0]["linked"].asBoolean())
        assertEquals("not_mapped", mate.post("/api/v1/requests", mapOf("titleId" to movieId)).errorCode())

        link(owner, id, "5", mateUser)
        assertEquals(true, mate.get("/api/v1/me/request-targets").body[0]["linked"].asBoolean())
        val placed = mate.post("/api/v1/requests", mapOf("titleId" to movieId))
        assertEquals(201, placed.status, placed.toString())
        assertEquals("pending", placed.body["status"].asString())
        assertEquals(321, placed.body["requestId"].asInt())
        verifyRequest(
            """{"mediaType":"movie","mediaId":$movieTmdb,"userId":5,"is4k":false,"serverId":0,""" +
                """"profileId":4,"rootFolder":"/movies"}""",
        )

        val (showId, showTmdb, _) = show()
        mate.post("/api/v1/requests", mapOf("titleId" to showId, "connectionId" to id, "seasons" to listOf(1)))
        verifyRequest("""{"mediaType":"tv","mediaId":$showTmdb,"userId":5,"is4k":false,"seasons":[1]}""")
        assertEquals(
            404,
            loggedIn(fixtures.user("Buiten Staander")).post("/api/v1/requests", mapOf("titleId" to movieId)).status,
        )
        assertEquals(404, mate.post("/api/v1/requests", mapOf("titleId" to Long.MAX_VALUE)).status)
    }

    @Test
    fun `webhook events older than 14 days are cleaned up`() {
        val (ownerUser, mateUser) = household()
        val (connectionId, _) = jellyfin(loggedIn(ownerUser), mateUser)
        listOf(20L, 13L).forEach { days ->
            db
                .insertInto(WEBHOOK_EVENT)
                .set(WEBHOOK_EVENT.CONNECTION_ID, connectionId)
                .set(WEBHOOK_EVENT.KIND, "PlaybackStop")
                .set(WEBHOOK_EVENT.PAYLOAD, JSONB.valueOf("{}"))
                .set(WEBHOOK_EVENT.RECEIVED_AT, OffsetDateTime.now().minusDays(days))
                .execute()
        }
        assertTrue(retention.run().getValue("deleted") as Int >= 1)
        assertEquals(1, db.fetchCount(WEBHOOK_EVENT, WEBHOOK_EVENT.CONNECTION_ID.eq(connectionId)))
    }

    /** A fake Seerr with one Radarr and users 1 (the owner) and 5 (unlinked yet); the connection id. */
    private fun seerr(owner: ApiClient): Long {
        server.stubFor(get("/api/v1/status").willReturn(okJson("""{"version":"2.7.0"}""")))
        val users =
            """[{"id":1,"displayName":"Eigenaar","email":"owner@example.test"},
               {"id":5,"jellyfinUsername":"kasper"}]"""
        server.stubFor(
            get(
                urlPathEqualTo("/api/v1/user"),
            ).withHeader("X-Api-Key", equalTo(API_KEY)).willReturn(okJson("""{"results":$users}""")),
        )
        server.stubFor(
            get(
                "/api/v1/service/radarr",
            ).willReturn(okJson("""[{"id":0,"name":"Radarr","is4k":false,"isDefault":true}]""")),
        )
        val detail = """{"profiles":[{"id":4,"name":"HD-1080p"}],"rootFolders":[{"id":1,"path":"/movies"}]}"""
        server.stubFor(get("/api/v1/service/radarr/0").willReturn(okJson(detail)))
        server.stubFor(post("/api/v1/request").willReturn(okJson("""{"id":321,"status":1}""")))
        val (id, token) = connect(owner, "seerr")
        assertEquals(null, token)
        return id
    }

    private fun verifyRequest(json: String) {
        server.verify(postRequestedFor(urlPathEqualTo("/api/v1/request")).withRequestBody(equalToJson(json)))
    }
}
