package nl.lijstr.admin

import nl.lijstr.catalog.TitleMerges
import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.AUDIT_LOG
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.JOB_RUN
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.WATCH
import nl.lijstr.support.ApiClient
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.jooq.JSONB
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdminIntegrationTest : IntegrationTest() {
    @Autowired
    lateinit var merges: TitleMerges

    private fun admin() = fixtures.user("Ada Beheer", setOf(Permission.MOVIES, Permission.ADMIN))

    private fun film(
        imdb: String? = null,
        title: String = "Dubbelfilm ${tmdb.incrementAndGet()}",
    ): Long =
        db
            .insertInto(TITLE)
            .set(TITLE.KIND, "movie")
            .set(TITLE.TMDB_ID, tmdb.incrementAndGet())
            .set(TITLE.IMDB_ID, imdb)
            .set(TITLE.ORIGINAL_TITLE, title)
            .set(TITLE.YEAR, 2001.toShort())
            .returning(TITLE.ID)
            .fetchSingle()
            .id!!

    private fun rate(
        user: Fixtures.User,
        title: Long,
        score: String,
        daysAgo: Long,
    ): Long =
        db
            .insertInto(RATING)
            .set(RATING.USER_ID, user.id)
            .set(RATING.TITLE_ID, title)
            .set(RATING.SCORE, BigDecimal(score))
            .set(RATING.CREATED_AT, OffsetDateTime.now().minusDays(daysAgo))
            .returning(RATING.ID)
            .fetchSingle()
            .id!!

    private fun state(
        user: Fixtures.User,
        title: Long,
        answer: String = "yes",
        wants: Boolean = false,
    ) {
        db
            .insertInto(
                TITLE_STATE,
            ).set(TITLE_STATE.USER_ID, user.id)
            .set(TITLE_STATE.TITLE_ID, title)
            .set(TITLE_STATE.ANSWER, answer)
            .set(TITLE_STATE.WANT_TO_SEE, wants)
            .execute()
    }

    private fun answer(
        user: Fixtures.User,
        title: Long,
    ) = db
        .selectFrom(TITLE_STATE)
        .where(TITLE_STATE.USER_ID.eq(user.id), TITLE_STATE.TITLE_ID.eq(title))
        .fetchSingle()
        .let { it.answer to it.wantToSee }

    private class MergeScene(
        val anna: Fixtures.User,
        val group: Long,
        val keep: Long,
        val drop: Long,
        val annaOld: Long,
        val annaNew: Long,
    )

    @Test
    fun `duplicates merge with keep winning, and the merge undoes exactly`() {
        val scene = mergeScene()
        val api = loggedIn(admin())
        assertEquals(403, loggedIn(scene.anna).get("/api/v1/admin/titles/duplicates").status)
        merged(api, scene)
        undone(api, scene)
        val (keep, drop) = scene.keep to scene.drop
        assertEquals(204, api.post("/api/v1/admin/titles/duplicates/dismiss", mapOf("a" to drop, "b" to keep)).status)
        assertTrue(
            api.get("/api/v1/admin/titles/duplicates").body.values().none {
                it["a"]["title"]["id"].asLong() ==
                    keep
            },
        )
        assertEquals(400, api.post("/api/v1/admin/titles/merge", mapOf("keep" to keep, "drop" to keep)).status)
        // No TMDB key in tests.
        assertEquals(503, api.post("/api/v1/admin/titles/$keep/refresh").status)
        assertEquals(404, api.get("/api/v1/admin/titles/by-tmdb/1").status)
    }

    @Test
    fun `duplicates by title and year, and a pair matching both ways shows once as imdb`() {
        val n = tmdb.incrementAndGet()
        val a = film(title = "Tweeling $n")
        val b = film(title = "TWEELING $n")
        val imdb = "tt8$n"
        val c = film(imdb, title = "Drieling $n")
        val d = film(imdb, title = "drieling $n")
        val dupes =
            loggedIn(admin())
                .get("/api/v1/admin/titles/duplicates")
                .body
                .values()
                .associate {
                    (it["a"]["title"]["id"].asLong() to it["b"]["title"]["id"].asLong()) to
                        it["why"].asString()
                }
        assertEquals("title_year", dupes[a to b])
        assertEquals("imdb", dupes[c to d])
        assertEquals(1, dupes.keys.count { it == c to d })
    }

    /** Anna rated both (newest on keep) and answered both; Bram only has the duplicate. Both on one group list. */
    private fun mergeScene(): MergeScene {
        val anna = fixtures.user("Anna Dubbel")
        val bram = fixtures.user("Bram Dubbel")
        val (group, _) = fixtures.group(false, true, false, anna, bram)
        val imdb = "tt9${tmdb.get()}"
        val keep = film(imdb)
        val drop = film(imdb)
        val annaOld = rate(anna, drop, "6.0", 10)
        val annaNew = rate(anna, keep, "8.0", 1)
        rate(bram, drop, "7.0", 3)
        // Not seen on keep but wanted; seen on the duplicate: combined, seen wins and Wil zien goes.
        state(anna, keep, "no", wants = true)
        state(anna, drop)
        state(bram, drop)
        listOf(keep, drop).forEach {
            db
                .insertInto(GROUP_TITLE)
                .set(GROUP_TITLE.GROUP_ID, group)
                .set(GROUP_TITLE.TITLE_ID, it)
                .execute()
        }
        db
            .insertInto(
                WATCH,
            ).set(
                WATCH.USER_ID,
                bram.id,
            ).set(WATCH.TITLE_ID, drop)
            .set(WATCH.PRECISION, "none")
            .set(WATCH.SOURCE, "manual")
            .execute()
        return MergeScene(anna, group, keep, drop, annaOld, annaNew)
    }

    private fun merged(
        api: ApiClient,
        scene: MergeScene,
    ) = with(scene) {
        val dupes =
            api.get("/api/v1/admin/titles/duplicates").body.values().filter {
                it["a"]["title"]["id"].asLong() ==
                    keep
            }
        assertEquals("imdb", dupes.single()["why"].asString())
        assertEquals(2, dupes.single()["b"]["ratings"].asInt())

        val merged = api.post("/api/v1/admin/titles/merge", mapOf("keep" to keep, "drop" to drop))
        assertEquals(200, merged.status, merged.toString())
        assertEquals(2, merged.body["moved"]["rating"].asInt())
        assertEquals(keep, merges.redirect(drop))
        assertEquals(0, db.fetchCount(RATING, RATING.TITLE_ID.eq(drop)))
        assertEquals(setOf(annaNew), latest(anna.id, keep))
        assertEquals("yes" to false, answer(anna, keep))
        assertEquals(1, db.fetchCount(GROUP_TITLE, GROUP_TITLE.GROUP_ID.eq(group)))
        assertEquals(1, db.fetchCount(WATCH, WATCH.TITLE_ID.eq(keep)))
        assertTrue(
            api.get("/api/v1/admin/titles/duplicates").body.values().none {
                it["a"]["title"]["id"].asLong() ==
                    keep
            },
        )
        assertEquals(409, api.post("/api/v1/admin/titles/merge", mapOf("keep" to keep, "drop" to drop)).status)
    }

    private fun undone(
        api: ApiClient,
        scene: MergeScene,
    ) = with(scene) {
        val entry =
            api.get("/api/v1/admin/audit?area=title").body["entries"].values().first {
                it["action"].asString() ==
                    "title.merge"
            }
        assertTrue(entry["undoable"].asBoolean())
        val undone = api.post("/api/v1/admin/audit/${entry["id"].asLong()}/undo")
        assertEquals(200, undone.status, undone.toString())
        assertEquals("title.merge.undo", undone.body["entries"][0]["action"].asString())
        assertNull(merges.redirect(drop))
        assertEquals(setOf(annaOld), latest(anna.id, drop))
        assertEquals(setOf(annaNew), latest(anna.id, keep))
        assertEquals(2, db.fetchCount(TITLE_STATE, TITLE_STATE.TITLE_ID.eq(drop)))
        assertEquals("no" to true, answer(anna, keep))
        assertEquals(2, db.fetchCount(GROUP_TITLE, GROUP_TITLE.GROUP_ID.eq(group)))
        assertEquals(1, db.fetchCount(WATCH, WATCH.TITLE_ID.eq(drop)))
        assertEquals(409, api.post("/api/v1/admin/audit/${entry["id"].asLong()}/undo").status)
    }

    private fun latest(
        user: Long,
        title: Long,
    ) = db
        .select(RATING.ID)
        .from(RATING)
        .where(RATING.USER_ID.eq(user), RATING.TITLE_ID.eq(title), RATING.LATEST.isTrue)
        .fetchSet(RATING.ID)

    @Test
    fun `jobs list and run now`() {
        val api = loggedIn(admin())
        val jobs =
            api
                .get("/api/v1/admin/jobs")
                .body
                .values()
                .associateBy { it["name"].asString() }
        assertTrue(
            jobs.keys.containsAll(
                listOf("imdb-ratings", "tmdb-refresh", "tmdb-episodes", "yir-snapshots", "audit-retention"),
            ),
        )
        assertEquals("0 50 4 * * *", jobs.getValue("audit-retention")["cron"].asString())
        assertTrue(jobs.getValue("tmdb-episodes")["cron"].isNull)

        val started = api.post("/api/v1/admin/jobs/audit-retention/run")
        assertEquals(202, started.status, started.toString())
        val runId = started.body["runId"].asLong()
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (db.fetchValue(JOB_RUN.STATUS, JOB_RUN.ID.eq(runId)) == "running" &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.onSpinWait()
        }
        assertEquals("succeeded", db.fetchValue(JOB_RUN.STATUS, JOB_RUN.ID.eq(runId)))
        val last =
            api
                .get(
                    "/api/v1/admin/jobs",
                ).body
                .values()
                .first { it["name"].asString() == "audit-retention" }["last"]
        assertEquals(runId, last["id"].asLong())
        assertEquals(404, api.post("/api/v1/admin/jobs/nope/run").status)
        assertTrue(
            api.get("/api/v1/admin/audit?area=job").body["entries"].values().any {
                it["action"].asString() ==
                    "job.run"
            },
        )
    }

    @Test
    fun `feedback with a screenshot lands in the inbox`() {
        val user = fixtures.user("Fien Feedback")
        val client = loggedIn(user)
        val png = MockMultipartFile("screenshot", "s.png", "image/png", byteArrayOf(1, 2, 3))
        val request =
            MockMvcRequestBuilders
                .multipart("/api/v1/feedback")
                .file(png)
                .param("text", "De knop doet niks")
                .param("pageUrl", "/films")
        client.cookies.forEach { (n, v) -> request.cookie(jakarta.servlet.http.Cookie(n, v)) }
        client.cookies["XSRF-TOKEN"]?.let { request.header("X-XSRF-TOKEN", it) }
        val res = mockMvc.perform(request).andReturn().response
        assertEquals(201, res.status, res.contentAsString)

        val api = loggedIn(admin())
        val item =
            api.get("/api/v1/admin/feedback?status=new").body.values().first {
                it["user"]["id"].asLong() ==
                    user.id
            }
        assertTrue(item["hasScreenshot"].asBoolean())
        val id = item["id"].asLong()
        val shot = api.get("/api/v1/admin/feedback/$id/screenshot")
        assertEquals(MediaType.IMAGE_PNG_VALUE, shot.raw.contentType)
        assertEquals(3, shot.raw.contentAsByteArray.size)
        assertEquals(204, api.patch("/api/v1/admin/feedback/$id", mapOf("status" to "done")).status)
        assertTrue(
            api
                .get("/api/v1/admin/feedback?status=new")
                .body
                .values()
                .none { it["id"].asLong() == id },
        )
        assertEquals(400, api.patch("/api/v1/admin/feedback/$id", mapOf("status" to "weg")).status)
        assertEquals(403, client.get("/api/v1/admin/feedback").status)
    }

    @Test
    fun `quotes and memes`() {
        val api = loggedIn(admin())
        val quote = api.post("/api/v1/admin/quotes", mapOf("quote" to "Dat is geen film, dat is een ervaring."))
        assertEquals(201, quote.status)
        val id = quote.body["id"].asLong()
        assertEquals("Anders", api.put("/api/v1/admin/quotes/$id", mapOf("quote" to "Anders")).body["quote"].asString())
        assertTrue(
            api
                .get("/api/v1/admin/quotes")
                .body
                .values()
                .any { it["id"].asLong() == id },
        )
        assertEquals(204, api.delete("/api/v1/admin/quotes/$id").status)
        assertEquals(404, api.delete("/api/v1/admin/quotes/$id").status)

        val meme =
            api.post(
                "/api/v1/admin/memes",
                mapOf(
                    "src" to "https://example.test/m.gif",
                    "width" to 300,
                    "height" to 200,
                ),
            )
        val memeId = meme.body["id"].asLong()
        assertEquals(
            "Ondertitel",
            api
                .put(
                    "/api/v1/admin/memes/$memeId",
                    mapOf(
                        "src" to "https://example.test/m.gif",
                        "subtitle" to "Ondertitel",
                        "width" to 3,
                        "height" to 2,
                    ),
                ).body["subtitle"]
                .asString(),
        )
        assertEquals(
            1,
            api
                .get("/api/v1/admin/memes")
                .body
                .values()
                .count { it["id"].asLong() == memeId },
        )
        assertEquals(204, api.delete("/api/v1/admin/memes/$memeId").status)
        assertEquals(400, api.post("/api/v1/admin/quotes", mapOf("quote" to " ")).status)
        val audited = { kind: String, target: Long ->
            db
                .select(AUDIT_LOG.ACTION)
                .from(AUDIT_LOG)
                .where(AUDIT_LOG.TARGET_KIND.eq(kind), AUDIT_LOG.TARGET_ID.eq(target))
                .orderBy(AUDIT_LOG.ID)
                .fetch(AUDIT_LOG.ACTION)
        }
        assertEquals(listOf("quote.add", "quote.edit", "quote.delete"), audited("quote", id))
        assertEquals(listOf("meme.add", "meme.edit", "meme.delete"), audited("meme", memeId))
    }

    @Test
    fun `connections overview without secrets, unmatched queue with discard and undo`() {
        val owner = fixtures.user("Otto Server")
        db
            .insertInto(CONNECTION)
            .set(CONNECTION.OWNER_ID, owner.id)
            .set(CONNECTION.KIND, "jellyfin")
            .set(CONNECTION.NAME, "Thuis")
            .set(CONNECTION.BASE_URL, "http://jellyfin.test")
            .set(CONNECTION.API_KEY_ENC, byteArrayOf(1))
            .set(CONNECTION.LAST_OK_AT, OffsetDateTime.now())
            .execute()
        val api = loggedIn(admin())
        val res = api.get("/api/v1/admin/connections")
        val mine = res.body["connections"].values().first { it["ownerId"].asLong() == owner.id }
        assertTrue(mine["healthy"].asBoolean())
        assertFalse(res.raw.contentAsString.contains("jellyfin.test"))
        assertEquals("Otto Server", res.body["users"][owner.id.toString()]["displayName"].asString())

        val pending = """{"listIds":[1,2]}"""
        val row =
            db
                .insertInto(UNMATCHED_TITLE)
                .set(UNMATCHED_TITLE.OLD_MOVIE_ID, tmdb.incrementAndGet().toLong())
                .set(UNMATCHED_TITLE.OLD_TITLE, "Rare oude titel")
                .set(UNMATCHED_TITLE.PENDING, JSONB.valueOf(pending))
                .returning(UNMATCHED_TITLE.ID)
                .fetchSingle()
                .id!!
        assertTrue(
            api
                .get("/api/v1/admin/unmatched-titles?open=true")
                .body
                .values()
                .any { it["id"].asLong() == row },
        )
        val discarded = api.post("/api/v1/admin/unmatched-titles/$row/discard")
        assertTrue(discarded.body["discarded"].asBoolean(), discarded.toString())
        assertEquals(0, discarded.body["waiting"].asInt())
        assertTrue(
            api
                .get("/api/v1/admin/unmatched-titles?open=true")
                .body
                .values()
                .none { it["id"].asLong() == row },
        )
        assertEquals(409, api.post("/api/v1/admin/unmatched-titles/$row/discard").status)
        val entry =
            api.get("/api/v1/admin/audit?area=unmatched").body["entries"].values().first {
                it["target"]["id"].asLong() ==
                    row
            }
        assertEquals(200, api.post("/api/v1/admin/audit/${entry["id"].asLong()}/undo").status)
        val back =
            api
                .get("/api/v1/admin/unmatched-titles?open=true")
                .body
                .values()
                .first { it["id"].asLong() == row }
        assertEquals(2, back["waiting"].asInt())
        assertFalse(back["discarded"].asBoolean())
    }

    private companion object {
        const val WAIT_MS = 10_000L
        val tmdb = AtomicInteger((System.nanoTime() % 1_000_000).toInt() + 70_000_000)
    }
}
