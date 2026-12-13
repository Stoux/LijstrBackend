package nl.lijstr.catalog.order

import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroup
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupEpisode
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupPart
import nl.lijstr.catalog.external.tmdb.TmdbEpisodeGroupSummary
import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.AUDIT_LOG
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_ENTRY
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.springframework.http.HttpMethod
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EpisodeOrderIntegrationTest : IntegrationTest() {
    @MockitoBean
    private lateinit var tmdb: TmdbClient

    private val tmdbId = nextTmdb()
    private var showId = 0L

    @BeforeEach
    fun show() {
        showId =
            db
                .insertInto(TITLE)
                .set(TITLE.KIND, "show")
                .set(TITLE.TMDB_ID, tmdbId)
                .set(TITLE.ORIGINAL_TITLE, "Testserie $tmdbId")
                .returning(TITLE.ID)
                .fetchSingle()
                .id!!
        val season =
            db
                .insertInto(SEASON)
                .set(SEASON.TITLE_ID, showId)
                .set(SEASON.NUMBER, 1.toShort())
                .returning(SEASON.ID)
                .fetchSingle()
                .id
        (1..4).forEach { n ->
            db
                .insertInto(EPISODE)
                .set(EPISODE.SEASON_ID, season)
                .set(EPISODE.TITLE_ID, showId)
                .set(EPISODE.NUMBER, n.toShort())
                .execute()
        }
        val eps = { from: Int -> (from..from + 1).mapIndexed { i, e -> TmdbEpisodeGroupEpisode(e.toLong(), 1, e, i) } }
        val group =
            TmdbEpisodeGroup(
                "dvd",
                "DVD",
                3,
                listOf(TmdbEpisodeGroupPart("a", "Disc 1", 1, eps(1)), TmdbEpisodeGroupPart("b", "Disc 2", 2, eps(3))),
            )
        `when`(tmdb.enabled).thenReturn(true)
        `when`(tmdb.episodeGroups(anyLong())).thenReturn(emptyList())
        `when`(tmdb.episodeGroups(tmdbId.toLong())).thenReturn(listOf(TmdbEpisodeGroupSummary("dvd", "DVD", 3, 2, 4)))
        `when`(tmdb.episodeGroup(anyString())).thenReturn(null)
        `when`(tmdb.episodeGroup("dvd")).thenReturn(group)
    }

    @Test
    fun `someone suggests a group, the admin approves and the order switches`() {
        val fan = loggedIn(fixtures.user("Serie Fan", setOf(Permission.SHOWS)))
        val groups = fan.get("/api/v1/shows/$showId/episode-groups")
        assertEquals(200, groups.status, groups.toString())
        assertEquals("dvd", groups.body[0]["type"].asString())
        assertEquals(2, groups.body[0]["seasons"].asInt())

        val suggested =
            fan.post(
                "/api/v1/shows/$showId/episode-order-suggestions",
                mapOf(
                    "groupId" to "dvd",
                    "note" to " DVD klopt ",
                ),
            )
        assertEquals(201, suggested.status, suggested.toString())
        val id = suggested.body["id"].asLong()
        assertEquals("DVD klopt", suggested.body["note"].asString())
        // Asking again gives the same open suggestion.
        assertEquals(
            id,
            fan.post("/api/v1/shows/$showId/episode-order-suggestions", mapOf("groupId" to "dvd")).body["id"].asLong(),
        )
        assertEquals(
            404,
            fan.post("/api/v1/shows/$showId/episode-order-suggestions", mapOf("groupId" to "other")).status,
        )
        assertEquals(403, fan.get("/api/v1/admin/episode-order-suggestions").status)

        val admin = loggedIn(fixtures.admin())
        val queue =
            admin
                .get("/api/v1/admin/episode-order-suggestions")
                .body
                .values()
                .first { it["id"].asLong() == id }
        assertEquals("DVD", queue["groupName"].asString())
        assertEquals("aired", queue["currentOrder"].asString())
        assertEquals(showId, queue["show"]["id"].asLong())
        assertEquals("Serie Fan", queue["suggestedBy"]["displayName"].asString())

        val approved = admin.post("/api/v1/admin/episode-order-suggestions/$id/approve")
        assertEquals("DVD" to "dvd", approved.body["order"].asString() to approved.body["groupId"].asString())
        assertEquals(4, db.fetchCount(EPISODE_ORDER_ENTRY, EPISODE_ORDER_ENTRY.TITLE_ID.eq(showId)))
        assertEquals(
            1,
            db.fetchCount(AUDIT_LOG, AUDIT_LOG.ACTION.eq("episode_order.approve"), AUDIT_LOG.TARGET_ID.eq(showId)),
        )
        assertEquals(404, admin.post("/api/v1/admin/episode-order-suggestions/$id/reject").status)
        assertTrue(
            admin
                .get("/api/v1/admin/episode-order-suggestions")
                .body
                .values()
                .none { it["id"].asLong() == id },
        )
    }

    @Test
    fun `the admin rejects, or sets the order directly`() {
        val fan = loggedIn(fixtures.user("Serie Fan", setOf(Permission.SHOWS)))
        val id =
            fan
                .post(
                    "/api/v1/shows/$showId/episode-order-suggestions",
                    mapOf("groupId" to "dvd"),
                ).body["id"]
                .asLong()
        val admin = loggedIn(fixtures.admin())
        assertEquals(204, admin.post("/api/v1/admin/episode-order-suggestions/$id/reject").status)

        assertEquals(
            "DVD",
            admin
                .call(
                    HttpMethod.PUT,
                    "/api/v1/admin/shows/$showId/episode-order",
                    mapOf("groupId" to "dvd"),
                ).body["order"]
                .asString(),
        )
        assertEquals(
            "aired",
            admin
                .call(
                    HttpMethod.PUT,
                    "/api/v1/admin/shows/$showId/episode-order",
                    mapOf("groupId" to null),
                ).body["order"]
                .asString(),
        )
        assertEquals(0, db.fetchCount(EPISODE_ORDER_ENTRY, EPISODE_ORDER_ENTRY.TITLE_ID.eq(showId)))
        val audited =
            db
                .select(AUDIT_LOG.ACTION)
                .from(AUDIT_LOG)
                .where(AUDIT_LOG.TARGET_ID.eq(showId), AUDIT_LOG.ACTION.like("episode_order.%"))
                .fetch(AUDIT_LOG.ACTION)
        assertEquals(
            1 to 2,
            audited.count { it == "episode_order.reject" } to audited.count { it == "episode_order.set" },
        )
        assertEquals(
            403,
            fan.call(HttpMethod.PUT, "/api/v1/admin/shows/$showId/episode-order", mapOf("groupId" to null)).status,
        )
        assertEquals(
            404,
            admin
                .call(
                    HttpMethod.PUT,
                    "/api/v1/admin/shows/${Long.MAX_VALUE}/episode-order",
                    mapOf("groupId" to null),
                ).status,
        )
        // Movie-only people don't get the picker.
        assertEquals(403, loggedIn(fixtures.user()).get("/api/v1/shows/$showId/episode-groups").status)
    }

    private companion object {
        val ids = AtomicInteger((System.nanoTime() % 1_000_000).toInt() + 70_000_000)

        fun nextTmdb() = ids.incrementAndGet()
    }
}
