package nl.lijstr.integrations

import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.playback.PlaybackPoll
import nl.lijstr.integrations.playback.PlaybackService
import nl.lijstr.integrations.server.ExternalIds
import nl.lijstr.integrations.server.RawPlay
import nl.lijstr.platform.jooq.Tables.PLAYBACK
import nl.lijstr.platform.jooq.Tables.SEEN_SUGGESTION
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.platform.jooq.Tables.WEBHOOK_EVENT
import nl.lijstr.support.ApiClient
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RecordApplicationEvents
class PlaybackFlowTest : IntegrationsTestBase() {
    @Autowired
    lateinit var events: ApplicationEvents

    @Autowired
    lateinit var poll: PlaybackPoll

    @Autowired
    lateinit var playback: PlaybackService

    @Autowired
    lateinit var connections: ConnectionStore

    private val json = JsonMapper.builder().build()

    private fun payload(
        name: String,
        change: ObjectNode.() -> Unit,
    ): String {
        val node =
            json.readTree(
                javaClass.getResourceAsStream("/integrations/$name.json")!!.readAllBytes(),
            ) as ObjectNode
        node.change()
        return node.toString()
    }

    private fun hook(
        token: String,
        body: String,
    ): ApiClient.Response = client().post("/api/v1/webhooks/$token", body, csrf = false)

    @Test
    fun `a finished movie becomes one suggestion, and confirming logs the watch`() {
        val (ownerUser, mateUser) = household()
        val (connectionId, token) = jellyfin(loggedIn(ownerUser), mateUser)
        val (titleId, tmdb) = movie()
        val body = payload("jellyfin-playback-stop-movie") { put("Provider_tmdb", tmdb.toString()) }

        assertEquals(204, hook(token, body).status)
        // Plugin retry or poll: same playback, no second suggestion.
        assertEquals(204, hook(token, body).status)
        assertEquals(1, db.fetchCount(PLAYBACK, PLAYBACK.USER_ID.eq(mateUser.id)))
        assertEquals(2, db.fetchCount(WEBHOOK_EVENT, WEBHOOK_EVENT.CONNECTION_ID.eq(connectionId)))

        val mate = loggedIn(mateUser)
        val inbox = mate.get("/api/v1/me/suggestions")
        assertEquals(1, inbox.body.size(), inbox.toString())
        val suggestion = inbox.body[0]
        assertEquals(titleId, suggestion["title"]["id"].asLong())
        assertEquals(
            listOf(PlaybackSuggested(mateUser.id, suggestion["id"].asLong(), titleId, emptyList())),
            events.stream(PlaybackSuggested::class.java).filter { it.userId == mateUser.id }.toList(),
        )
        assertEquals("Thuisserver", suggestion["connectionName"].asString())
        // Not yours to confirm.
        assertEquals(
            404,
            loggedIn(ownerUser).post("/api/v1/me/suggestions/${suggestion["id"].asLong()}/confirm").status,
        )

        val confirmed = mate.post("/api/v1/me/suggestions/${suggestion["id"].asLong()}/confirm")
        assertEquals(1, confirmed.body["watches"].asInt(), confirmed.toString())
        val watch = db.selectFrom(WATCH).where(WATCH.USER_ID.eq(mateUser.id), WATCH.TITLE_ID.eq(titleId)).fetchSingle()
        assertEquals("server", watch.whereKind)
        assertEquals(connectionId, watch.whereConnectionId)
        assertEquals("playback", watch.source)
        assertEquals("exact", watch.precision)
        assertEquals(OffsetDateTime.parse("2026-12-10T20:58:02Z").toInstant(), watch.watchedAt!!.toInstant())
        assertEquals(
            "yes",
            db
                .selectFrom(
                    TITLE_STATE,
                ).where(TITLE_STATE.USER_ID.eq(mateUser.id), TITLE_STATE.TITLE_ID.eq(titleId))
                .fetchSingle()
                .answer,
        )
        assertEquals(0, mate.get("/api/v1/me/suggestions").body.size())
        assertEquals(404, mate.post("/api/v1/me/suggestions/${suggestion["id"].asLong()}/dismiss").status)
    }

    @Test
    fun `a binge is one suggestion with its episodes, confirm can pick some`() {
        val (ownerUser, mateUser) = household()
        val (_, token) = jellyfin(loggedIn(ownerUser), mateUser)
        val (showId, showTmdb, episodes) = show()
        stubJellyfinShow("aaaa000000000000000000000000s001", showTmdb)

        listOf(1, 2).forEach { n ->
            val body =
                payload("jellyfin-playback-stop-episode") {
                    put("ItemId", "ep$n")
                    put("EpisodeNumber", n)
                    put("UtcTimestamp", "2026-12-10T2$n:00:00Z")
                }
            assertEquals(204, hook(token, body).status)
        }
        // Stopped halfway: ignored.
        val partial =
            payload("jellyfin-playback-stop-episode") {
                put("ItemId", "ep3").put("EpisodeNumber", 3).put("PlaybackPositionTicks", 1L)
            }
        hook(token, partial)

        val mate = loggedIn(mateUser)
        val inbox = mate.get("/api/v1/me/suggestions").body
        assertEquals(1, inbox.size())
        assertEquals(showId, inbox[0]["title"]["id"].asLong())
        assertEquals(listOf(1, 2), inbox[0]["episodes"].values().map { it["number"].asInt() })
        assertEquals(2, inbox[0]["playedAt"].size())
        // One event, for the first episode; the second joined the open suggestion.
        assertEquals(
            listOf(listOf(episodes[0])),
            events
                .stream(
                    PlaybackSuggested::class.java,
                ).filter { it.userId == mateUser.id }
                .map { it.episodeIds }
                .toList(),
        )

        val confirmed =
            mate.post(
                "/api/v1/me/suggestions/${inbox[0]["id"].asLong()}/confirm",
                mapOf("episodeIds" to listOf(episodes[0])),
            )
        assertEquals(1, confirmed.body["watches"].asInt())
        assertEquals(
            listOf(episodes[0]),
            db
                .select(WATCH.EPISODE_ID)
                .from(WATCH)
                .where(WATCH.USER_ID.eq(mateUser.id))
                .fetch(WATCH.EPISODE_ID),
        )
        // Shows get their status from episode watches; the title state stays untouched.
        assertEquals(0, db.fetchCount(TITLE_STATE, TITLE_STATE.USER_ID.eq(mateUser.id)))
        assertEquals(listOf(PlaybackLogged(mateUser.id, showId)), events.stream(PlaybackLogged::class.java).toList())
    }

    @Test
    fun `the same play reported twice at once is one suggestion`() {
        val (ownerUser, mateUser) = household()
        val (connectionId, _) = jellyfin(loggedIn(ownerUser), mateUser)
        val connection = connections.find(connectionId)!!
        val films = List(FILMS) { movie().second }

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            films.forEach { tmdb ->
                val play =
                    RawPlay(
                        MATE_SERVER_ID,
                        "item-$tmdb",
                        episode = false,
                        ids = ExternalIds(tmdb = tmdb.toLong()),
                        playedAt = Instant.parse("2026-12-10T20:00:00Z"),
                        finished = true,
                    )
                val start = CyclicBarrier(REPORTS)
                List(REPORTS) {
                    pool.submit {
                        start.await()
                        playback.record(connection, listOf(play))
                    }
                }.forEach { it.get() }
            }
        }

        assertEquals(FILMS, db.fetchCount(SEEN_SUGGESTION, SEEN_SUGGESTION.USER_ID.eq(mateUser.id)))
        assertEquals(FILMS, db.fetchCount(PLAYBACK, PLAYBACK.USER_ID.eq(mateUser.id)))
    }

    @Test
    fun `a file with two episodes counts for both, from the webhook and again from the poll`() {
        val (ownerUser, mateUser) = household()
        val (connectionId, token) = jellyfin(loggedIn(ownerUser), mateUser)
        val (_, showTmdb, _) = show()
        stubJellyfinShow("aaaa000000000000000000000000s001", showTmdb)
        val body =
            payload("jellyfin-playback-stop-episode") {
                put("ItemId", "double").put("EpisodeNumber", 1).put("EpisodeNumberEnd", 2)
                put("UtcTimestamp", "2026-12-10T21:00:00Z")
            }
        assertEquals(204, hook(token, body).status)
        val polled =
            """
            {"Items":[{"Id":"double","Type":"Episode","SeriesId":"aaaa000000000000000000000000s001",
              "ParentIndexNumber":1,"IndexNumber":1,"IndexNumberEnd":2,"ProviderIds":{},
              "UserData":{"Played":true,"LastPlayedDate":"2026-12-10T21:00:01Z"}}]}
            """.trimIndent()
        server.stubFor(
            get(urlPathEqualTo("/Items")).withQueryParam("Filters", equalTo("IsPlayed")).willReturn(okJson(polled)),
        )
        pollFrom(connectionId, OffsetDateTime.parse("2026-12-10T20:00:00Z"))
        assertEquals(mapOf("same playback" to 2), poll.poll(connections.find(connectionId)!!).skipped)

        val inbox = loggedIn(mateUser).get("/api/v1/me/suggestions").body
        assertEquals(1, inbox.size())
        assertEquals(listOf(1, 2), inbox[0]["episodes"].values().map { it["number"].asInt() })
    }

    @Test
    fun `unmapped people and unknown titles get nothing, dismiss drops a suggestion`() {
        val (ownerUser, mateUser) = household()
        val (_, token) = jellyfin(loggedIn(ownerUser), mateUser)
        val (_, tmdb) = movie()
        hook(
            token,
            payload("jellyfin-playback-stop-movie") {
                put("Provider_tmdb", tmdb.toString()).put("UserId", "cccc0000000000000000000000000002")
            },
        )
        // No ids we can place (a home video): skipped without asking TMDB.
        hook(token, payload("jellyfin-playback-stop-movie") { remove(listOf("Provider_tmdb", "Provider_imdb")) })
        assertEquals(0, db.fetchCount(SEEN_SUGGESTION, SEEN_SUGGESTION.USER_ID.eq(mateUser.id)))
        // Not JSON at all: logged, still a 204 so the plugin doesn't retry.
        assertEquals(204, hook(token, "nope").status)
        // An unknown token is a 404 whatever the body; a known one takes at most 1 MB of JSON.
        val huge = "x".repeat(1024 * 1024 + 1)
        assertEquals(404, hook("not-a-token", huge).status)
        val tooBig = hook(token, huge)
        assertEquals(413 to "payload_too_large", tooBig.status to tooBig.body["errorCode"].asString())

        hook(token, payload("jellyfin-playback-stop-movie") { put("Provider_tmdb", tmdb.toString()) })
        val mate = loggedIn(mateUser)
        val id = mate.get("/api/v1/me/suggestions").body[0]["id"].asLong()
        assertEquals(204, mate.post("/api/v1/me/suggestions/$id/dismiss").status)
        assertEquals(
            "dismissed",
            db
                .selectFrom(SEEN_SUGGESTION)
                .where(SEEN_SUGGESTION.ID.eq(id))
                .fetchSingle()
                .resolved,
        )
        assertEquals(0, db.fetchCount(WATCH, WATCH.USER_ID.eq(mateUser.id)))
    }

    @Test
    fun `auto-log writes the watch straight away`() {
        val (ownerUser, mateUser) = household()
        val owner = loggedIn(ownerUser)
        val (connectionId, token) = jellyfin(owner, mateUser)
        owner.patch("/api/v1/connections/$connectionId", mapOf("autoLog" to true))
        val (titleId, tmdb) = movie()
        hook(token, payload("jellyfin-playback-stop-movie") { put("Provider_tmdb", tmdb.toString()) })
        assertEquals(1, db.fetchCount(WATCH, WATCH.USER_ID.eq(mateUser.id).and(WATCH.TITLE_ID.eq(titleId))))
        assertEquals(0, loggedIn(mateUser).get("/api/v1/me/suggestions").body.size())
        assertEquals(0, events.stream(PlaybackSuggested::class.java).filter { it.userId == mateUser.id }.count())
    }

    @Test
    fun `the poll fallback finds plays the webhook missed`() {
        val (ownerUser, mateUser) = household()
        val (connectionId, _) = jellyfin(loggedIn(ownerUser), mateUser)
        val (titleId, tmdb) = movie()
        val (_, showTmdb, _) = show()
        stubJellyfinShow("show-1", showTmdb)
        val items =
            """
            {"Items":[
              {"Id":"m1","Type":"Movie","ProviderIds":{"Tmdb":"$tmdb"},
               "UserData":{"Played":true,"LastPlayedDate":"2026-12-11T10:00:00Z"}},
              {"Id":"e2","Type":"Episode","SeriesId":"show-1","ParentIndexNumber":1,"IndexNumber":2,"ProviderIds":{},
               "UserData":{"Played":true,"LastPlayedDate":"2026-12-11T09:00:00Z"}},
              {"Id":"old","Type":"Movie","ProviderIds":{"Tmdb":"$tmdb"},
               "UserData":{"Played":true,"LastPlayedDate":"2026-12-01T10:00:00Z"}}
            ]}
            """.trimIndent()
        server.stubFor(
            get(urlPathEqualTo("/Items"))
                .withQueryParam("userId", equalTo("bbbb0000000000000000000000000001"))
                .withQueryParam("Filters", equalTo("IsPlayed"))
                .willReturn(okJson(items)),
        )
        pollFrom(connectionId, OffsetDateTime.parse("2026-12-11T08:00:00Z"))
        val outcome = poll.poll(connections.find(connectionId)!!)
        assertEquals(2, outcome.suggested, outcome.toString())
        assertEquals(
            1,
            db.fetchCount(
                SEEN_SUGGESTION,
                SEEN_SUGGESTION.USER_ID.eq(mateUser.id).and(SEEN_SUGGESTION.TITLE_ID.eq(titleId)),
            ),
        )
        assertEquals(
            OffsetDateTime.parse("2026-12-11T10:00:00Z").toInstant(),
            connections.find(connectionId)!!.polledAt!!.toInstant(),
        )
        // Same window again: nothing new.
        pollFrom(connectionId, OffsetDateTime.parse("2026-12-11T08:00:00Z"))
        assertEquals(0, poll.poll(connections.find(connectionId)!!).suggested)
        // Everything else on the shared database at least doesn't throw.
        poll.pollAll()
    }

    @Test
    fun `plex scrobbles arrive as multipart`() {
        val (ownerUser, mateUser) = household()
        val (_, token) = plex(loggedIn(ownerUser), mateUser)
        val (movieId, tmdb) = movie()
        val scrobble =
            payload("plex-scrobble-movie") { (get("Account") as ObjectNode).put("id", 7) }
                .replace("tmdb://406", "tmdb://$tmdb")
        val res = mockMvc.perform(multipart("/api/v1/webhooks/$token").param("payload", scrobble)).andReturn().response
        assertEquals(204, res.status)
        val mine = SEEN_SUGGESTION.USER_ID.eq(mateUser.id).and(SEEN_SUGGESTION.TITLE_ID.eq(movieId))
        assertEquals(1, db.fetchCount(SEEN_SUGGESTION, mine))
    }

    @Test
    fun `plex history is polled for the mapped accounts`() {
        val (ownerUser, mateUser) = household()
        val (id, _) = plex(loggedIn(ownerUser), mateUser)
        val (showId, showTmdb, _) = show()
        val at = OffsetDateTime.of(2026, 12, 11, 20, 0, 0, 0, ZoneOffset.UTC).toEpochSecond()
        val history =
            listOf(
                """{"ratingKey":"8003","grandparentRatingKey":"8000","type":"episode","parentIndex":1,"index":3,""" +
                    """"accountID":7,"viewedAt":$at}""",
                """{"ratingKey":"9","type":"movie","accountID":1,"viewedAt":$at}""",
                """{"ratingKey":"8003","type":"episode","accountID":7,"viewedAt":1000}""",
            )
        server.stubFor(
            get(urlPathEqualTo("/status/sessions/history/all"))
                .willReturn(okJson(history.joinToString(",", """{"MediaContainer":{"Metadata":[""", "]}}"))),
        )
        server.stubFor(get("/library/metadata/8003").willReturn(okJson(plexGuids(""))))
        server.stubFor(get("/library/metadata/8000").willReturn(okJson(plexGuids("""{"id":"tmdb://$showTmdb"}"""))))
        val since = OffsetDateTime.parse("2026-12-11T08:00:00Z")
        pollFrom(id, since)
        val outcome = poll.poll(connections.find(id)!!)
        assertEquals(1, outcome.suggested, outcome.toString())
        val suggestion = db.selectFrom(SEEN_SUGGESTION).where(SEEN_SUGGESTION.TITLE_ID.eq(showId)).fetchSingle()
        assertEquals(1, suggestion.episodeIds!!.size)
        assertTrue(connections.find(id)!!.polledAt!!.isAfter(since))
    }

    private fun plexGuids(guids: String) = """{"MediaContainer":{"Metadata":[{"Guid":[$guids]}]}}"""

    /** A Plex connection with [mate] on account 7; (id, webhook token). */
    private fun plex(
        owner: ApiClient,
        mate: nl.lijstr.support.Fixtures.User,
    ): Pair<Long, String> {
        val identity = """{"MediaContainer":{"machineIdentifier":"plexmachine0001","friendlyName":"testplex"}}"""
        server.stubFor(get("/").withHeader("X-Plex-Token", equalTo(API_KEY)).willReturn(okJson(identity)))
        val accounts = """[{"id":0,"name":""},{"id":1,"name":"Eigenaar"},{"id":7,"name":"kasper"}]"""
        server.stubFor(get("/accounts").willReturn(okJson("""{"MediaContainer":{"Account":$accounts}}""")))
        val (id, token) = connect(owner, "plex")
        val listed = owner.get("/api/v1/connections/$id/accounts").body.values()
        assertEquals(listOf("1", "7"), listed.map { it["serverUserId"].asString() }.sorted())
        link(owner, id, "7", mate)
        return id to token!!
    }

    private companion object {
        const val REPORTS = 4
        const val FILMS = 10
    }
}
