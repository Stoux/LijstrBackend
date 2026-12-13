package nl.lijstr.importer.site2014

import io.mockk.every
import io.mockk.mockk
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.fixture
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbFindResult
import nl.lijstr.catalog.external.tmdb.TmdbGenre
import nl.lijstr.catalog.external.tmdb.TmdbListItem
import nl.lijstr.catalog.external.tmdb.TmdbShow
import nl.lijstr.importer.IMPORT_PROFILE
import nl.lijstr.importer.ImportStore
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.SCORE_HINT
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.SEASON_STATE
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.support.Fixtures
import org.jooq.DSLContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.ActiveProfiles
import org.testcontainers.mysql.MySQLContainer
import java.math.BigDecimal
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@SpringBootTest(properties = ["lijstr.test.context=site2014"])
@ActiveProfiles(IMPORT_PROFILE)
@Import(TestcontainersConfiguration::class, Site2014ImporterTest.FakeTmdb::class)
class Site2014ImporterTest(
    @Autowired private val sync: CatalogSync,
    @Autowired private val shows: ShowCatalog,
    @Autowired private val dsl: DSLContext,
) {
    private class Scene(
        val importer: Site2014Importer,
        val anna: Long,
        val bram: Long,
        val one: Long,
        val two: Long,
        val group: Long,
    )

    @Test
    fun `the 2014 series fill the gaps, existing v3 data wins, a re-run changes nothing`() {
        val scene = scene()
        val report = scene.importer.run()
        // Show 3 isn't on TMDB, so not clean; everything else went in.
        assertFalse(report.clean)
        assertEquals(listOf("shows matched"), report.checks.filterNot { it.ok }.map { it.name })
        val expected =
            mapOf(
                "shows on TMDB" to 2,
                "lines of unmapped people (skipped)" to 1,
                "line: gezien" to 1,
                "line: op TV" to 1,
                "line: tot S{n}" to 1,
                "line: nee" to 1,
                "answers written" to 4,
                "season states kept" to 1,
                "reviews written" to 1,
                "reviews kept (already rated)" to 1,
                "hints written" to 2,
                "shows put on the group list" to 2,
            )
        assertEquals(expected, expected.mapValues { report.counts[it.key] })
        // Listed by whoever had the earliest 2014 line on it.
        assertEquals(
            setOf(scene.one to scene.anna, scene.two to scene.anna),
            dsl
                .select(GROUP_TITLE.TITLE_ID, GROUP_TITLE.ADDED_BY)
                .from(GROUP_TITLE)
                .where(GROUP_TITLE.GROUP_ID.eq(scene.group))
                .fetchSet { it.value1() to it.value2() },
        )
        anna(scene)
        // Bram: his own season state and rating stay; NNI left no trace.
        assertEquals(listOf("some"), states(scene.bram, scene.one))
        assertEquals(
            "no",
            dsl.fetchValue(
                TITLE_STATE.ANSWER,
                TITLE_STATE.USER_ID.eq(scene.bram).and(TITLE_STATE.TITLE_ID.eq(scene.two)),
            ),
        )

        val again = scene.importer.run().counts
        listOf(
            "answers written",
            "season states written",
            "reviews written",
            "hints written",
            "shows put on the group list",
        ).forEach {
            assertEquals(0, again[it], it)
        }
    }

    /** Anna wanted show 1 and saw all of it in 2014, dated by the change log; show 2 on TV. */
    private fun anna(scene: Scene) {
        val (anna, one, two) = Triple(scene.anna, scene.one, scene.two)
        val state =
            dsl
                .selectFrom(
                    TITLE_STATE,
                ).where(TITLE_STATE.USER_ID.eq(anna), TITLE_STATE.TITLE_ID.eq(one))
                .fetchSingle()
        assertEquals("yes" to false, state.answer to state.wantToSee)
        assertEquals(
            LocalDate.of(2013, 5, 1),
            state.answeredAt!!.atZoneSameInstant(ZoneId.of("Europe/Amsterdam")).toLocalDate(),
        )
        assertEquals(listOf("all", "all", "all"), states(anna, one))
        assertEquals(listOf("some", "some"), states(anna, two))
        val hint =
            dsl
                .selectFrom(
                    SCORE_HINT,
                ).where(SCORE_HINT.USER_ID.eq(anna), SCORE_HINT.TITLE_ID.eq(one))
                .fetchSingle()
        assertEquals("++" to BigDecimal("8.2"), hint.hint to hint.startScore)
        val review = dsl.selectFrom(RATING).where(RATING.USER_ID.eq(anna), RATING.TITLE_ID.eq(one)).fetchSingle()
        assertEquals("Heel goed" to null, review.review to review.score)
        assertEquals("?", dsl.fetchValue(SCORE_HINT.HINT, SCORE_HINT.USER_ID.eq(anna).and(SCORE_HINT.TITLE_ID.eq(two))))
    }

    /** Already in v3: Bram rated show 2 and has a state on show 1's first season; Anna wants show 1. */
    private fun scene(): Scene {
        val fixtures = Fixtures(dsl)
        val anna = fixtures.user("Anna Twintig")
        val bram = fixtures.user("Bram Twintig")
        val importer =
            Site2014Importer(
                { Site2014Dump(mysql.jdbcUrl, mysql.username, mysql.password).read() },
                sync,
                shows,
                dsl,
                mapOf("anna" to anna.id, "bram" to bram.id),
                Files.createTempDirectory("import-2014"),
            )
        val two = sync.findOrPull(nl.lijstr.catalog.TitleKind.SHOW, 9_000_002)!!
        val one = sync.findOrPull(nl.lijstr.catalog.TitleKind.SHOW, 9_000_001)!!
        dsl
            .insertInto(
                RATING,
            ).set(RATING.USER_ID, bram.id)
            .set(RATING.TITLE_ID, two)
            .set(RATING.SCORE, BigDecimal("6.0"))
            .execute()
        val s1 = season(one, 1)
        dsl
            .insertInto(
                SEASON_STATE,
            ).set(SEASON_STATE.USER_ID, bram.id)
            .set(SEASON_STATE.SEASON_ID, s1)
            .set(SEASON_STATE.STATE, "some")
            .execute()
        dsl
            .insertInto(
                TITLE_STATE,
            ).set(TITLE_STATE.USER_ID, anna.id)
            .set(TITLE_STATE.TITLE_ID, one)
            .set(TITLE_STATE.WANT_TO_SEE, true)
            .execute()
        dsl
            .insertInto(USER_GROUP)
            .set(USER_GROUP.NAME, ImportStore.LEGACY_GROUP_NAME)
            .set(USER_GROUP.SLUG, ImportStore.LEGACY_GROUP_SLUG)
            .onConflictDoNothing()
            .execute()
        val group = dsl.fetchValue(USER_GROUP.ID, USER_GROUP.SLUG.eq(ImportStore.LEGACY_GROUP_SLUG))!!
        return Scene(importer, anna.id, bram.id, one, two, group)
    }

    private fun season(
        titleId: Long,
        number: Int,
    ) = dsl.fetchValue(SEASON.ID, SEASON.TITLE_ID.eq(titleId).and(SEASON.NUMBER.eq(number.toShort())))!!

    private fun states(
        userId: Long,
        titleId: Long,
    ) = dsl
        .select(SEASON_STATE.STATE)
        .from(SEASON_STATE)
        .join(SEASON)
        .on(SEASON.ID.eq(SEASON_STATE.SEASON_ID))
        .where(SEASON_STATE.USER_ID.eq(userId), SEASON.TITLE_ID.eq(titleId))
        .orderBy(SEASON.NUMBER)
        .fetch(SEASON_STATE.STATE)

    @TestConfiguration(proxyBeanMethods = false)
    class FakeTmdb {
        @Bean
        @Primary
        fun fakeTmdbClient(): TmdbClient {
            val base =
                ExternalApiConfiguration.snakeCaseMapper().readValue(
                    fixture("tmdb/tv-95396.json"),
                    TmdbShow::class.java,
                )
            val known = setOf(9_000_001L, 9_000_002L)
            return mockk {
                every { enabled } returns true
                every { findByImdbId(any()) } answers {
                    val id = firstArg<String>().removePrefix("tt").toLong()
                    TmdbFindResult(tvResults = listOfNotNull(TmdbListItem(id).takeIf { id in known }))
                }
                every { show(any()) } answers
                    { firstArg<Long>().takeIf { it in known }?.let { base.copy(id = it, name = "Proef $it") } }
                every { genres(any(), any()) } returns listOf(TmdbGenre(18, "Drama"))
            }
        }
    }

    private companion object {
        val mysql: MySQLContainer =
            MySQLContainer("mysql:8.0").withInitScript("importer/site2014-fixture.sql").apply {
                start()
            }
    }
}
