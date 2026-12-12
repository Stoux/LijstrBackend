package nl.lijstr.importer

import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** One full import run: read the dump, match movies, write everything, report. Safe to run again. */
class LegacyImporter(
    private val dump: () -> LegacyData,
    private val matcher: MovieMatcher,
    private val store: ImportStore,
    private val dsl: DSLContext,
    private val reportDir: Path,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun run(): ImportReport {
        val started = System.nanoTime()
        val data = dump()
        log.info(
            "Read the dump: {} users, {} movies, {} rating rows",
            data.users.size,
            data.movies.size,
            data.ratings.size,
        )
        val plan = ImportPlan.of(data)
        val resolutions = store.resolutions()
        val match = matcher.match(data.movies, resolutions.associate { it.oldMovieId to it.resolvedTitleId })
        val shared =
            match.titles.entries
                .groupBy({ it.value }, { it.key })
                .filterValues { it.size > 1 }
        check(shared.isEmpty()) { "Old movies share a TMDB title, merge them first: ${shared.values}" }
        store.write(plan, match.titles, match.unmatched, resolutions)
        val report = ImportReport.build(data, plan, match, dsl, Duration.ofNanos(System.nanoTime() - started))
        val file = reportDir.resolve("import-${LocalDateTime.now().format(STAMP)}.md")
        Files.createDirectories(reportDir)
        Files.writeString(file, report.markdown())
        log.info("{} (report: {})", report.summary(), file)
        report.checks
            .filterNot {
                it.ok
            }.forEach { log.warn("Count mismatch {}: dump {}, postgres {}", it.name, it.expected, it.actual) }
        return report
    }

    private companion object {
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
