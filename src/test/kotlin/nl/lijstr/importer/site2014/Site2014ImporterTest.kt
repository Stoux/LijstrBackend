package nl.lijstr.importer.site2014

import io.mockk.every
import io.mockk.mockk
import nl.lijstr.TestcontainersConfiguration
import nl.lijstr.catalog.CatalogSync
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
import nl.lijstr.platform.jooq.Tables.IMPORT_HINT
import nl.lijstr.platform.jooq.Tables.RATING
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
    fun `the 2014 series become hint cards only, v3 data stays as it was, a re-run changes nothing`() {
        val scene = scene()
        val report = scene.importer.run()
        // Show 3 isn't on TMDB, so not clean; everything else went in.
        assertFalse(report.clean)
        assertEquals(listOf("shows matched"), report.checks.filterNot { it.ok }.map { it.name })
        val expected =
            mapOf(
                "people left out on purpose" to 1,
                "people without a Lijstr user (skipped)" to 0,
                // Show 4: Bram said nee, only Kim (left out) saw it.
                "shows only answered with nee (left out)" to 1,
                "shows" to 3,
                "shows on TMDB" to 2,
                "lines of unmapped people (skipped)" to 2,
                "line: gezien" to 1,
                "line: op TV" to 1,
                "line: tot S{n}" to 1,
                "line: nee" to 1,
                "hints written" to 4,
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
        // No answers, progress or reviews from 2014: Bram's own state and rating are all there is.
        assertEquals(listOf("some"), states(scene.bram, scene.one))
        assertEquals(emptyList<String>(), states(scene.anna, scene.one))
        assertEquals(0, dsl.fetchCount(TITLE_STATE, TITLE_STATE.ANSWER.ne("none")))
        assertEquals(1, dsl.fetchCount(RATING))
        val nee = hint(scene.bram, scene.two)
        assertEquals("no" to "Niks voor mij", nee.seen to nee.comment)

        val again = scene.importer.run().counts
        listOf("hints written", "shows put on the group list").forEach {
            assertEquals(0, again[it], it)
        }
    }

    /** Anna wanted show 1 and saw all of it in 2014, dated by the change log; show 2 on TV. */
    private fun anna(scene: Scene) {
        val (anna, one, two) = Triple(scene.anna, scene.one, scene.two)
        assertEquals(
            true,
            dsl.fetchValue(TITLE_STATE.WANT_TO_SEE, TITLE_STATE.USER_ID.eq(anna).and(TITLE_STATE.TITLE_ID.eq(one))),
        )
        val card = hint(anna, one)
        assertEquals(listOf("yes", "all", "3"), listOf(card.seen, card.progress, card.seasons.toString()))
        assertEquals("++" to BigDecimal("8.2"), card.hint to card.startScore)
        assertEquals("Heel goed", card.comment)
        assertEquals(
            LocalDate.of(2013, 5, 1),
            card.createdAt.atZoneSameInstant(ZoneId.of("Europe/Amsterdam")).toLocalDate(),
        )
        val tv = hint(anna, two)
        assertEquals("tv" to "?", tv.progress to tv.hint)
    }

    private fun hint(
        userId: Long,
        titleId: Long,
    ) = dsl
        .selectFrom(
            IMPORT_HINT,
        ).where(IMPORT_HINT.USER_ID.eq(userId), IMPORT_HINT.TITLE_ID.eq(titleId))
        .fetchSingle()

    /** Already in v3: Bram rated show 2 and has a state on show 1's first season; Anna wants show 1. */
    private fun scene(): Scene {
        val fixtures = Fixtures(dsl)
        val anna = fixtures.user("Anna Twintig")
        val bram = fixtures.user("Bram Twintig")
        val importer =
            Site2014Importer(
                { Site2014Dump(mysql.jdbcUrl, mysql.username, mysql.password).read() },
                sync,
                dsl,
                // Explicit: other tests' users share these first names. Kim is left out on purpose.
                mapOf("anna" to anna.id, "bram" to bram.id),
                setOf("kim"),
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
            val known = setOf(9_000_001L, 9_000_002L, 9_000_004L)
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
