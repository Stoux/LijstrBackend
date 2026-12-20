package nl.lijstr.integrations

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.support.ApiClient
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.springframework.http.HttpMethod
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger

/** A fake Jellyfin / Plex / Seerr on one WireMock server, plus catalog and people fixtures. */
abstract class IntegrationsTestBase : IntegrationTest() {
    protected val server: WireMockServer get() = WIREMOCK

    @BeforeEach
    fun resetServer() {
        WIREMOCK.resetAll()
    }

    /** An owner with the integrations permission and a group mate, both allowed movies and shows. */
    protected fun household(): Pair<Fixtures.User, Fixtures.User> {
        val all = setOf(Permission.MOVIES, Permission.SHOWS)
        val owner = fixtures.user("Eigenaar Test", all + Permission.INTEGRATIONS)
        val mate = fixtures.user("Kasper Testman", all)
        fixtures.group(false, true, true, owner, mate)
        return owner to mate
    }

    protected fun movie(): Pair<Long, Int> {
        val tmdb = nextTmdb()
        val id =
            db
                .insertInto(TITLE)
                .set(TITLE.KIND, "movie")
                .set(TITLE.TMDB_ID, tmdb)
                .set(TITLE.IMDB_ID, "tt$tmdb")
                .set(TITLE.ORIGINAL_TITLE, "Testfilm $tmdb")
                .returning(TITLE.ID)
                .fetchSingle()
                .id
        return id to tmdb
    }

    /** A show with one season of [episodes] episodes: (title id, tmdb id, episode ids). */
    protected fun show(episodes: Int = 3): Triple<Long, Int, List<Long>> {
        val tmdb = nextTmdb()
        val id =
            db
                .insertInto(TITLE)
                .set(TITLE.KIND, "show")
                .set(TITLE.TMDB_ID, tmdb)
                .set(TITLE.ORIGINAL_TITLE, "Testserie $tmdb")
                .returning(TITLE.ID)
                .fetchSingle()
                .id
        val season =
            db
                .insertInto(SEASON)
                .set(SEASON.TITLE_ID, id)
                .set(SEASON.NUMBER, 1.toShort())
                .returning(SEASON.ID)
                .fetchSingle()
                .id
        val ids =
            (1..episodes).map { n ->
                db
                    .insertInto(EPISODE)
                    .set(EPISODE.SEASON_ID, season)
                    .set(EPISODE.TITLE_ID, id)
                    .set(EPISODE.NUMBER, n.toShort())
                    .set(EPISODE.NAME, "Aflevering $n")
                    .returning(EPISODE.ID)
                    .fetchSingle()
                    .id!!
            }
        return Triple(id, tmdb, ids)
    }

    protected fun stubJellyfinBasics(users: List<Pair<String, String>>) {
        server.stubFor(
            get("/System/Info").withHeader("Authorization", equalTo("MediaBrowser Token=\"$API_KEY\"")).willReturn(
                okJson("""{"Id":"jf-server-1","ServerName":"testserver","Version":"10.10.7"}"""),
            ),
        )
        val list = users.joinToString(",", "[", "]") { (id, name) -> """{"Id":"$id","Name":"$name"}""" }
        server.stubFor(get("/Users").willReturn(okJson(list)))
    }

    protected fun stubJellyfinShow(
        seriesId: String,
        tmdb: Int,
    ) {
        server.stubFor(
            get(urlPathEqualTo("/Items"))
                .withQueryParam("Ids", equalTo(seriesId))
                .willReturn(
                    okJson("""{"Items":[{"Id":"$seriesId","Type":"Series","ProviderIds":{"Tmdb":"$tmdb"}}]}"""),
                ),
        )
    }

    /** Creates a Jellyfin connection through the API, maps [mate] to server user [mateServerId], gives them access. */
    protected fun jellyfin(
        owner: ApiClient,
        mate: Fixtures.User,
        mateServerId: String = MATE_SERVER_ID,
    ): Pair<Long, String> {
        stubJellyfinBasics(listOf(mateServerId to "Kasper", "cccc0000000000000000000000000002" to "Gast"))
        val (id, token) = connect(owner, "jellyfin")
        link(owner, id, mateServerId, mate)
        return id to token!!
    }

    /** POST /connections; (id, webhook token). */
    protected fun connect(
        owner: ApiClient,
        kind: String,
    ): Pair<Long, String?> {
        val body = mapOf("kind" to kind, "name" to "Thuisserver", "baseUrl" to server.baseUrl(), "apiKey" to API_KEY)
        val created = owner.post("/api/v1/connections", body)
        check(created.status == 201) { created.toString() }
        val url = created.body["webhookUrl"].takeUnless { it.isNull }?.asString()
        return created.body["connection"]["id"].asLong() to url?.substringAfterLast('/')
    }

    /** Pulls the accounts, confirms [mate] on [serverUserId] and puts them on the access list. */
    protected fun link(
        owner: ApiClient,
        connectionId: Long,
        serverUserId: String,
        mate: Fixtures.User,
    ) {
        owner.get("/api/v1/connections/$connectionId/accounts")
        val mapped =
            owner.putJson(
                "/api/v1/connections/$connectionId/accounts/$serverUserId",
                mapOf("userId" to mate.id, "state" to "confirmed"),
            )
        check(mapped.status == 200) { mapped.toString() }
        owner.putJson("/api/v1/connections/$connectionId/access", mapOf("userIds" to listOf(mate.id)))
    }

    protected fun ApiClient.putJson(
        path: String,
        body: Any,
    ) = call(HttpMethod.PUT, path, body)

    protected fun ids(response: ApiClient.Response): List<Long> = response.body.values().map { it["id"].asLong() }

    protected fun pollFrom(
        connectionId: Long,
        at: OffsetDateTime,
    ) {
        db
            .update(CONNECTION)
            .set(CONNECTION.POLLED_AT, at)
            .where(CONNECTION.ID.eq(connectionId))
            .execute()
    }

    companion object {
        const val API_KEY = "test-api-key-123"
        const val MATE_SERVER_ID = "bbbb0000000000000000000000000001"
        private val tmdbIds = AtomicInteger((System.nanoTime() % 1_000_000).toInt() + 50_000_000)

        fun nextTmdb() = tmdbIds.incrementAndGet()

        private val WIREMOCK: WireMockServer by lazy { WireMockServer(options().dynamicPort()).apply { start() } }
    }
}
