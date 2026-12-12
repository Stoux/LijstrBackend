package nl.lijstr.admin.unmatched

import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbKind
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.support.IntegrationTest
import org.jooq.JSONB
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.`when`
import org.springframework.test.context.bean.override.mockito.MockitoBean
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UnmatchedTitleIntegrationTest : IntegrationTest() {
    @MockitoBean
    private lateinit var tmdb: TmdbClient

    @BeforeEach
    fun tmdb() {
        val movie =
            ExternalApiConfiguration.snakeCaseMapper().readValue(
                fixture("tmdb/movie-406.json"),
                TmdbMovie::class.java,
            )
        `when`(tmdb.enabled).thenReturn(true)
        `when`(tmdb.movie(anyLong())).thenReturn(null)
        `when`(tmdb.movie(406)).thenReturn(movie)
        TmdbKind.entries.forEach { kind ->
            listOf(TmdbClient.NL, TmdbClient.EN).forEach { lang ->
                `when`(tmdb.genres(kind, lang)).thenReturn(listOf(TmdbGenre(18, "Drama")))
            }
        }
    }

    @Test
    fun `an admin picks the TMDB title and the waiting opinions attach`() {
        val admin = fixtures.admin()
        val fan = fixtures.user(displayName = "Fien Fan")
        val critic = fixtures.user(displayName = "Kees Kritisch")
        val groupId = legacyGroup()
        val id = unmatched(fan.id, critic.id)
        val client = loggedIn(admin)

        assertEquals(403, loggedIn(fan).get("/api/v1/admin/unmatched-titles").status)
        val listed =
            client
                .get("/api/v1/admin/unmatched-titles")
                .body
                .values()
                .first { it["id"].asLong() == id }
        assertEquals(4, listed["waiting"].asInt())
        assertEquals("Concert", listed["candidates"][0]["title"].asString())

        val resolved = client.post("/api/v1/admin/unmatched-titles/$id/resolve", mapOf("tmdbId" to 406))
        assertEquals(200, resolved.status, resolved.toString())
        assertEquals(2, resolved.body["attached"]["states"].asInt())
        assertEquals("La Haine", resolved.body["unmatched"]["resolvedTitle"]["displayTitle"].asString())
        val titleId = resolved.body["unmatched"]["resolvedTitle"]["id"].asLong()
        assertEquals(1, db.fetchCount(GROUP_TITLE, GROUP_TITLE.GROUP_ID.eq(groupId), GROUP_TITLE.TITLE_ID.eq(titleId)))
        assertEquals(
            "yes",
            db
                .select(TITLE_STATE.ANSWER)
                .from(TITLE_STATE)
                .where(TITLE_STATE.USER_ID.eq(fan.id))
                .fetchSingle()
                .value1(),
        )
        assertEquals(1, db.fetchCount(RATING, RATING.USER_ID.eq(fan.id), RATING.TITLE_ID.eq(titleId)))
        assertEquals(1, db.fetchCount(WATCH, WATCH.USER_ID.eq(fan.id), WATCH.PRECISION.eq("none")))
        assertNull(
            db
                .select(
                    UNMATCHED_TITLE.PENDING,
                ).from(UNMATCHED_TITLE)
                .where(UNMATCHED_TITLE.ID.eq(id))
                .fetchSingle()
                .value1(),
        )

        val again = client.post("/api/v1/admin/unmatched-titles/$id/resolve", mapOf("tmdbId" to 406))
        assertEquals(200, again.status)
        assertEquals(true, again.body["attached"].isNull)
        assertEquals(404, client.post("/api/v1/admin/unmatched-titles/$id/resolve", mapOf("tmdbId" to 1)).status)
        assertEquals(404, client.post("/api/v1/admin/unmatched-titles/999999/resolve", mapOf("tmdbId" to 406)).status)
    }

    @Test
    fun `skipping keeps it on the list`() {
        val id = unmatched(fixtures.user().id, fixtures.user().id)
        val client = loggedIn(fixtures.admin())

        val skipped = client.post("/api/v1/admin/unmatched-titles/$id/skip", mapOf("skipped" to true))

        assertEquals(200, skipped.status)
        assertEquals(true, skipped.body["skipped"].asBoolean())
        assertEquals(
            false,
            client
                .post(
                    "/api/v1/admin/unmatched-titles/$id/skip",
                    mapOf("skipped" to false),
                ).body["skipped"]
                .asBoolean(),
        )
    }

    private fun legacyGroup(): Long =
        db
            .select(USER_GROUP.ID)
            .from(USER_GROUP)
            .where(USER_GROUP.SLUG.eq("de-lijstr-og"))
            .fetchOne(USER_GROUP.ID)
            ?: fixtures.group().first.also {
                db
                    .update(USER_GROUP)
                    .set(USER_GROUP.SLUG, "de-lijstr-og")
                    .where(USER_GROUP.ID.eq(it))
                    .execute()
            }

    /** A parked movie: the fan saw and scored it, the critic said no with a reason. */
    private fun unmatched(
        fan: Long,
        critic: Long,
    ): Long {
        val pending =
            """
            {"groupTitle":{"addedBy":$fan,"addedAt":"2020-04-01T19:00:00Z"},
             "states":[{"userId":$fan,"answer":"yes","wantToSee":false,"answeredAt":"2020-04-01T19:00:00Z"},
                       {"userId":$critic,"answer":"no","wantToSee":false}],
             "ratings":[{"userId":$fan,"score":8.0,"latest":true,"createdAt":"2020-04-01T19:00:00Z"}],
             "watches":[{"userId":$fan,"createdAt":"2020-04-01T19:00:00Z"}],
             "comments":[],"listIds":[],"fieldHistory":[{"field":"year","oldValue":"2019","newValue":"2020"}],
             "rowCount":5}
            """.trimIndent()
        return db
            .insertInto(UNMATCHED_TITLE)
            .set(UNMATCHED_TITLE.OLD_MOVIE_ID, System.nanoTime() % 1_000_000)
            .set(UNMATCHED_TITLE.IMDB_ID, "tt0000013")
            .set(UNMATCHED_TITLE.OLD_TITLE, "Fixture Concert")
            .set(UNMATCHED_TITLE.YEAR, 2020.toShort())
            .set(UNMATCHED_TITLE.CANDIDATES, JSONB.valueOf("""[{"tmdbId":406,"title":"Concert","year":2020}]"""))
            .set(UNMATCHED_TITLE.PENDING, JSONB.valueOf(pending))
            .returning(UNMATCHED_TITLE.ID)
            .fetchSingle()
            .id
    }
}
