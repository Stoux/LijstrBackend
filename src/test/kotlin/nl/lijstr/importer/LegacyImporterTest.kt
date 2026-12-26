package nl.lijstr.importer

import io.mockk.every
import io.mockk.mockk
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbExternalIds
import nl.lijstr.catalog.external.tmdb.TmdbFindResult
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbListItem
import nl.lijstr.catalog.external.tmdb.TmdbMovie
import nl.lijstr.catalog.external.tmdb.TmdbPage
import nl.lijstr.platform.jooq.Tables.ACTIVITY
import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.LIST
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.Tables.USER_PERMISSION
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import nl.lijstr.platform.jooq.Tables.WATCH
import org.jooq.DSLContext
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.mysql.MySQLContainer
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest(properties = ["lijstr.import.parallelism=4"])
@ActiveProfiles(IMPORT_PROFILE)
@Import(TestcontainersConfiguration::class, LegacyImporterTest.FakeTmdb::class)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class LegacyImporterTest(
    @Autowired private val importer: LegacyImporter,
    @Autowired private val sync: CatalogSync,
    @Autowired private val dsl: DSLContext,
) {
    @Test
    @Order(0)
    fun `catalog only fills the catalog under the old ids and writes no user data`() {
        val prewarm =
            LegacyImporter(
                dump = { LegacyDump(mysql.jdbcUrl, mysql.username, mysql.password).read() },
                matcher = MovieMatcher(sync, dsl, refresh = false, parallelism = 2),
                store = ImportStore(dsl) { "{}" },
                dsl = dsl,
                reportDir = reportDir,
                catalogOnly = true,
            )
        val report = prewarm.run()

        assertTrue(report.clean)
        assertTrue(report.match.titles.isNotEmpty())
        assertEquals(report.match.titles.size, dsl.fetchCount(TITLE, TITLE.ID.`in`(report.match.titles.values)))
        assertEquals(0, dsl.fetchCount(APP_USER))
        assertEquals(0, dsl.fetchCount(UNMATCHED_TITLE))
    }

    @Test
    @Order(1)
    fun `imports the fixture dump and reads every count back`() {
        val report = importer.run()

        assertTrue(report.clean, report.markdown())
        val counts = report.checks.associate { it.name to it.actual }
        assertEquals(3, counts["users"])
        assertEquals(3, counts["permissions"])
        assertEquals(2, counts["e-mail digests"])
        assertEquals(6, counts["title states"])
        assertEquals(3, counts["answer yes"])
        assertEquals(1, counts["answer no"])
        assertEquals(1, counts["answer unsure"])
        assertEquals(2, counts["want to see"])
        assertEquals(3, counts["latest scores"])
        assertEquals(3, counts["latest reviews"])
        assertEquals(2, counts["rating history"])
        assertEquals(2, counts["answer history"])
        assertEquals(3, counts["watches (undated)"])
        assertEquals(1, counts["comments"])
        assertEquals(3, counts["lists"])
        assertEquals(3, counts["list items"])
        assertEquals(1, counts["field history"])
        assertEquals(1, counts["unmatched titles"])
        assertEquals(1, report.checks.single { it.name == "answer yes" }.staged)
        assertEquals(listOf(YearDiff(12, 2010, 2014)), report.match.yearDiffs)
        assertEquals(6, report.skipped.values.sum())
        assertTrue(report.summary().startsWith("Import clean"))
        assertTrue(Files.readString(Files.list(reportDir).findFirst().orElseThrow()).contains("| anna |"))
    }

    @Test
    @Order(2)
    fun `a dump that lost its emoji isn't clean`() {
        val data = LegacyDump(mysql.jdbcUrl, mysql.username, mysql.password).read()
        val lost = data.copy(ratings = data.ratings.map { it.copy(comment = it.comment?.replace("😭", "?")) })

        assertFalse(ImportReport.emojiLost(data))
        assertTrue(ImportReport.emojiLost(lost))
        val match = MatchResult(emptyMap(), emptyList(), emptyList(), 0, 0)
        val report = ImportReport(Duration.ZERO, 0, match, emptyList(), emptyList(), emptyMap(), emojiLost = true)
        assertFalse(report.clean)
        assertTrue("utf8mb4" in report.summary())
    }

    @Test
    @Order(2)
    fun `maps users and their settings`() {
        val anna = dsl.selectFrom(APP_USER).where(APP_USER.ID.eq(1)).fetchSingle()
        assertEquals("anna", anna.username)
        assertEquals("\$2a\$10\$fixturefixturefixturefixtureAAAA", anna.passwordHash)
        assertNull(anna.deactivatedAt)
        assertEquals(true, anna.profilePublic)
        assertEquals(
            "cees",
            dsl
                .select(APP_USER.DISPLAY_NAME)
                .from(APP_USER)
                .where(APP_USER.ID.eq(3))
                .fetchSingle()
                .value1(),
        )
        assertEquals(
            setOf("movies", "admin"),
            dsl
                .select(
                    USER_PERMISSION.PERMISSION,
                ).from(USER_PERMISSION)
                .where(USER_PERMISSION.USER_ID.eq(1))
                .fetchSet(USER_PERMISSION.PERMISSION),
        )
        val settings = dsl.selectFrom(USER_SETTING).fetchMap(USER_SETTING.USER_ID)
        assertEquals("weekly" to 1.toShort(), settings.getValue(1).digestInterval to settings.getValue(1).digestDay)
        assertEquals("monthly" to 28.toShort(), settings.getValue(2).digestInterval to settings.getValue(2).digestDay)
        assertEquals("off", settings.getValue(3).digestInterval)
    }

    @Test
    @Order(2)
    fun `maps the legacy group, opinions and lists`() {
        val group = dsl.selectFrom(USER_GROUP).fetchSingle()
        assertEquals("De Lijstr OG" to "de-lijstr-og", group.name to group.slug)
        assertEquals(true, group.public)
        assertEquals(
            setOf(10L, 11L, 12L),
            dsl.select(GROUP_TITLE.TITLE_ID).from(GROUP_TITLE).fetchSet(GROUP_TITLE.TITLE_ID),
        )

        val annaOn10 =
            dsl
                .selectFrom(
                    RATING,
                ).where(RATING.USER_ID.eq(1), RATING.TITLE_ID.eq(10))
                .orderBy(RATING.CREATED_AT)
                .fetch()
        assertEquals(listOf(false, true), annaOn10.map { it.latest })
        assertEquals(BigDecimal("6.5"), annaOn10[0].score)
        assertEquals(annaOn10[1].createdAt, annaOn10[0].supersededAt)
        assertEquals("public", annaOn10[1].visibility)
        assertEquals("Nog steeds goed 😭", annaOn10[1].review)
        val whyNot = dsl.selectFrom(RATING).where(RATING.USER_ID.eq(1), RATING.TITLE_ID.eq(11)).fetchSingle()
        assertNull(whyNot.score)
        assertEquals("Te eng", whyNot.review)

        val watch = dsl.selectFrom(WATCH).where(WATCH.USER_ID.eq(2)).fetchSingle()
        assertEquals(12L to "none", watch.titleId to watch.precision)
        assertNull(watch.watchedAt)
        val wantOnly =
            dsl
                .selectFrom(
                    TITLE_STATE,
                ).where(TITLE_STATE.USER_ID.eq(3), TITLE_STATE.TITLE_ID.eq(12))
                .fetchSingle()
        assertEquals("none" to true, wantOnly.answer to wantOnly.wantToSee)

        assertEquals(
            listOf("kerstfilms", "kerstfilms-2", "lijst-7"),
            dsl
                .select(LIST.SLUG)
                .from(LIST)
                .orderBy(LIST.ID)
                .fetch(LIST.SLUG),
        )
        assertEquals(
            "Proefje Twee",
            dsl
                .select(
                    TITLE_TEXT.TITLE,
                ).from(TITLE_TEXT)
                .where(TITLE_TEXT.TITLE_ID.eq(11), TITLE_TEXT.LANG.eq("nl"))
                .fetchSingle()
                .value1(),
        )

        val unmatched = dsl.selectFrom(UNMATCHED_TITLE).fetchSingle()
        assertEquals(13L to "tt0000013", unmatched.oldMovieId to unmatched.imdbId)
        assertTrue(unmatched.candidates.data().contains("Fixture Concert"))
        assertTrue(unmatched.pending.data().contains("\"score\""))
    }

    @Test
    @Order(2)
    fun `keeps an older answer without a score as history, until the next version`() {
        val bramEarlier =
            dsl
                .selectFrom(ANSWER_VERSION)
                .where(ANSWER_VERSION.USER_ID.eq(2))
                .orderBy(ANSWER_VERSION.TITLE_ID)
                .fetch()
        assertEquals(listOf(10L to "no", 12L to "no"), bramEarlier.map { it.titleId to it.answer })
        assertTrue(bramEarlier.all { it.supersededAt != null && it.supersededAt > it.createdAt })
    }

    @Test
    @Order(2)
    fun `puts the old history in the feed on its own dates`() {
        val lines = dsl.selectFrom(ACTIVITY).fetch()
        val byRating = lines.filter { it.ratingId != null }.associateBy { it.ratingId }
        val annaOn10 =
            dsl
                .selectFrom(RATING)
                .where(RATING.USER_ID.eq(1), RATING.TITLE_ID.eq(10))
                .orderBy(RATING.CREATED_AT)
                .fetch()
        assertEquals(listOf("rating", "review"), annaOn10.map { byRating.getValue(it.id).kind })
        assertEquals(annaOn10.map { it.createdAt }, annaOn10.map { byRating.getValue(it.id).at })
        val whyNot = dsl.selectFrom(RATING).where(RATING.USER_ID.eq(1), RATING.TITLE_ID.eq(11)).fetchSingle()
        assertEquals("review", byRating.getValue(whyNot.id).kind)
        assertEquals(dsl.fetchCount(RATING), byRating.size)

        val added = dsl.selectFrom(GROUP_TITLE).where(GROUP_TITLE.ADDED_BY.isNotNull).fetch()
        assertTrue(added.isNotEmpty())
        assertEquals(
            added.map { Triple(it.addedBy, it.titleId, it.addedAt) }.toSet(),
            lines.filter { it.kind == "group_title_added" }.map { Triple(it.actorId, it.titleId, it.at) }.toSet(),
        )
        assertEquals(dsl.fetchCount(COMMENT), lines.count { it.kind == "comment" && it.commentId != null })
    }

    @Test
    @Order(3)
    fun `a second run gives the same counts, and an admin's pick attaches the waiting opinions`() {
        val picked = assertNotNull(sync.syncMovie(TMDB_PICKED))
        dsl
            .update(UNMATCHED_TITLE)
            .set(UNMATCHED_TITLE.RESOLVED_TITLE_ID, picked)
            .set(UNMATCHED_TITLE.RESOLVED_BY, 1L)
            .execute()

        val report = importer.run()

        assertTrue(report.clean, report.markdown())
        assertEquals(0, report.match.fetched)
        assertEquals(4, report.checks.single { it.name == "answer yes" }.actual)
        assertEquals(
            picked,
            dsl
                .select(
                    WATCH.TITLE_ID,
                ).from(WATCH)
                .where(WATCH.USER_ID.eq(1), WATCH.TITLE_ID.eq(picked))
                .fetchSingle()
                .value1(),
        )
        val kept = dsl.selectFrom(UNMATCHED_TITLE).fetchSingle()
        assertEquals(picked to 1L, kept.resolvedTitleId to kept.resolvedBy)
        assertNull(kept.pending)
        assertEquals(4L, dsl.fetchValue("select nextval(pg_get_serial_sequence('app_user', 'id'))"))
    }

    @TestConfiguration(proxyBeanMethods = false)
    class FakeTmdb {
        @Bean
        @Primary
        fun fakeTmdbClient(): TmdbClient {
            val base =
                ExternalApiConfiguration.snakeCaseMapper().readValue(
                    fixture("tmdb/movie-406.json"),
                    TmdbMovie::class.java,
                )

            fun movie(
                id: Long,
                title: String,
                released: String,
            ) = base.copy(
                id = id,
                title = title,
                originalTitle = title,
                releaseDate = released,
                externalIds = TmdbExternalIds("tt$id"),
            )
            val movies =
                mapOf(
                    1010L to movie(1010, "Fixture One", "1995-05-31"),
                    1011L to movie(1011, "Fixture Two", "2019-05-30"),
                    1012L to movie(1012, "Fixture Three", "2014-01-01"),
                    TMDB_PICKED to movie(TMDB_PICKED, "Fixture Concert", "2020-04-01"),
                )
            return mockk {
                every { enabled } returns true
                every { findByImdbId(any()) } answers {
                    val id = 1000L + firstArg<String>().removePrefix("tt").toLong()
                    TmdbFindResult(listOfNotNull(movies[id]?.let { TmdbListItem(id) }))
                }
                every { movie(any()) } answers { movies[firstArg()] }
                every { search(any(), any(), any()) } returns
                    TmdbPage(
                        results =
                            listOf(
                                TmdbListItem(
                                    TMDB_PICKED,
                                    mediaType = "movie",
                                    title = "Fixture Concert",
                                    releaseDate = "2020-04-01",
                                ),
                            ),
                    )
                every { genres(any(), any()) } returns listOf(TmdbGenre(18, "Drama"))
            }
        }
    }

    companion object {
        const val TMDB_PICKED = 2013L
        private val reportDir = Files.createTempDirectory("lijstr-import")
        private val mysql = MySQLContainer("mysql:8.0").withInitScript("importer/legacy-fixture.sql").apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("lijstr.import.mysql-url") { mysql.jdbcUrl }
            registry.add("lijstr.import.mysql-user") { mysql.username }
            registry.add("lijstr.import.mysql-password") { mysql.password }
            registry.add("lijstr.import.report-dir") { reportDir.toString() }
        }
    }
}
