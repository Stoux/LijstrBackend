package nl.lijstr.importer.site2014

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.catalog.TitleKind
import nl.lijstr.importer.CountCheck
import nl.lijstr.importer.ImportStore
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A run of the 2014 import; aggregates only, so it's safe to log and share. */
data class Site2014Report(
    val counts: Map<String, Int>,
    val checks: List<CountCheck>,
) {
    val clean: Boolean get() = checks.all { it.ok }

    fun markdown(): String =
        buildString {
            appendLine("# 2014 site import\n")
            appendLine(if (clean) "Clean." else "**NOT clean.**")
            appendLine("\n| what | count |\n|---|---:|")
            counts.forEach { (k, v) -> appendLine("| $k | $v |") }
            appendLine("\n| check | expected | actual | ok |\n|---|---:|---:|---|")
            checks.forEach {
                appendLine(
                    "| ${it.name} | ${it.expected} | ${it.actual} | ${if (it.ok) "yes" else "**NO**"} |",
                )
            }
        }
}

/** What writing the lines did. */
private class Applied(
    val writer: Site2014Writer,
    val kinds: Map<String, Int>,
    val missingSeasons: Int,
    val noTitle: Int,
)

/**
 * The 2014 PHP site's series (import-mapping.md "2014 site") on top of an imported v3 database: shows
 * by their IMDb id through TMDB, lines of the people in [people] (table prefix → Lijstr user id; the
 * rest are skipped and counted). Re-runnable, existing v3 data wins.
 */
class Site2014Importer(
    private val dump: () -> Site2014Data,
    private val sync: CatalogSync,
    private val shows: ShowCatalog,
    private val dsl: DSLContext,
    private val people: Map<String, Long>,
    private val reportDir: Path,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun run(): Site2014Report {
        val data = dump()
        val titles = data.shows.mapNotNull { show -> title(show)?.let { show.number to it } }.toMap()
        val known =
            dsl
                .select(APP_USER.ID)
                .from(APP_USER)
                .where(APP_USER.ID.`in`(people.values))
                .fetchSet(APP_USER.ID)
        val mapped = data.rows.filterKeys { people[it] in known }
        val applied = dsl.transactionResult { tx -> apply(Site2014Writer(tx.dsl()), data, mapped, titles) }
        val lines = mapped.values.sumOf { it.size }
        val report =
            Site2014Report(
                counts = counts(data, titles, mapped, applied),
                checks =
                    listOf(
                        CountCheck("shows matched", data.shows.size.toLong(), titles.size.toLong()),
                        CountCheck(
                            "lines planned",
                            lines.toLong(),
                            (applied.kinds.values.sum() + applied.noTitle).toLong(),
                        ),
                        CountCheck("mapped people known in v3", people.size.toLong(), known.size.toLong()),
                    ),
            )
        Files.createDirectories(reportDir)
        val file = reportDir.resolve("import-2014-${LocalDateTime.now().format(STAMP)}.md")
        Files.writeString(file, report.markdown())
        log.info("2014 import {}: {} (report: {})", if (report.clean) "clean" else "NOT clean", report.counts, file)
        return report
    }

    private fun apply(
        writer: Site2014Writer,
        data: Site2014Data,
        mapped: Map<String, List<Row2014>>,
        titles: Map<Int, Long>,
    ): Applied {
        val seasonIds = shows.seasonIds(titles.values)
        val byNumber = data.shows.associateBy { it.number }
        val kinds = sortedMapOf<String, Int>()
        var missing = 0
        var noTitle = 0
        val first = mutableMapOf<Long, Pair<Long, OffsetDateTime>>()
        mapped.forEach { (person, rows) ->
            rows.forEach { row ->
                val show = byNumber[row.show]
                val titleId = titles[row.show]
                if (show == null || titleId == null) {
                    noTitle++
                } else {
                    val plan = Site2014Rules.plan(row, show)
                    kinds.merge(plan.kind, 1, Int::plus)
                    val at = noon(data.changed[person to row.show] ?: FALLBACK)
                    val userId = people.getValue(person)
                    missing += writer.write(userId, titleId, plan, seasonIds[titleId].orEmpty(), at)
                    first.merge(titleId, userId to at) { a, b -> if (b.second < a.second) b else a }
                }
            }
        }
        // Every 2014 show goes on the legacy group's list, like every imported movie.
        legacyGroup()?.let { group ->
            titles.values.forEach { titleId ->
                val (by, at) = first[titleId] ?: (null to fallbackAt())
                writer.list(group, titleId, by, at)
            }
        }
        return Applied(writer, kinds, missing, noTitle)
    }

    private fun counts(
        data: Site2014Data,
        titles: Map<Int, Long>,
        mapped: Map<String, List<Row2014>>,
        applied: Applied,
    ): Map<String, Int> {
        val w = applied.writer
        return linkedMapOf(
            "shows" to data.shows.size,
            "shows on TMDB" to titles.size,
            "people in the dump" to data.rows.size,
            "people mapped" to mapped.size,
            "lines of unmapped people (skipped)" to
                data.rows
                    .filterKeys { it !in mapped }
                    .values
                    .sumOf { it.size },
            "lines" to mapped.values.sumOf { it.size },
        ) + applied.kinds.mapKeys { "line: ${it.key}" } +
            linkedMapOf(
                "answers written" to w.answers.written,
                "answers kept (v3 had one)" to w.answers.kept,
                "season states written" to w.seasons.written,
                "season states kept" to w.seasons.kept,
                "seasons not in the catalog" to applied.missingSeasons,
                "reviews written" to w.reviews.written,
                "reviews kept (already rated)" to w.reviews.kept,
                "hints written" to w.hints.written,
                "hints kept" to w.hints.kept,
                "shows put on the group list" to w.listed.written,
                "shows already on the group list" to w.listed.kept,
            )
    }

    private fun legacyGroup(): Long? = dsl.fetchValue(USER_GROUP.ID, USER_GROUP.SLUG.eq(ImportStore.LEGACY_GROUP_SLUG))

    private fun fallbackAt(): OffsetDateTime = noon(FALLBACK)

    private fun noon(date: LocalDate): OffsetDateTime = date.atTime(NOON).atZone(AMSTERDAM).toOffsetDateTime()

    /** The show by its IMDb id, pulled in when new; null when TMDB has no show for it. */
    private fun title(show: Show2014): Long? =
        runCatching { sync.findByImdb(TitleKind.SHOW, show.imdbId) }
            .onFailure { log.warn("2014 show {}: TMDB lookup failed", show.number, it) }
            .getOrNull()
            ?.let { sync.findOrPull(TitleKind.SHOW, it) }

    private companion object {
        /** No change log line: "as of 2014" (Leon, 13 Dec). */
        val FALLBACK: LocalDate = LocalDate.of(2014, 12, 31)
        val NOON: LocalTime = LocalTime.NOON
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
