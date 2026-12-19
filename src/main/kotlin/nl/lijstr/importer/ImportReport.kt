package nl.lijstr.importer

import org.jooq.DSLContext
import java.time.Duration
import java.time.OffsetDateTime

data class CountCheck(
    val name: String,
    val expected: Long,
    val actual: Long,
    val staged: Long = 0,
) {
    val ok: Boolean get() = expected == actual
}

data class UserLine(
    val id: Long,
    val username: String,
    val permissions: List<String>,
    val lastRating: OffsetDateTime?,
    val lastLogin: OffsetDateTime?,
    val counts: Map<String, Long>,
    val ok: Boolean,
)

/** What a run did, with every count read back from Postgres next to what the dump says. */
data class ImportReport(
    val duration: Duration,
    val movies: Int,
    val match: MatchResult,
    val checks: List<CountCheck>,
    val users: List<UserLine>,
    val skipped: Map<String, Int>,
    /** No emoji anywhere in the old reviews and comments: mysqldump wrote them as `?` (see [NO_EMOJI]). */
    val emojiLost: Boolean = false,
) {
    val clean: Boolean get() = checks.all { it.ok } && users.all { it.ok } && !emojiLost

    /** Aggregates only, safe for logs. */
    fun summary(): String =
        "Import ${if (clean) "clean" else "NOT clean"} in ${duration.toSeconds()}s: " +
            "${match.titles.size}/$movies movies matched (${match.fetched} fetched, ${match.reused} reused), " +
            "${match.unmatched.size} unmatched, ${checks.count { !it.ok }} count mismatches, " +
            "${users.count { !it.ok }} user mismatches" +
            if (emojiLost) ". $NO_EMOJI" else ""

    /** The full report for `.audit/import/`; lists usernames, so it stays local. */
    fun markdown(): String =
        buildString {
            appendLine("# Lijstr import report")
            appendLine()
            appendLine(summary())
            appendLine()
            appendLine("## Counts (dump vs Postgres)\n")
            appendLine("| what | dump | postgres | staged (unmatched) | ok |\n|---|---:|---:|---:|---|")
            checks.forEach {
                appendLine(
                    "| ${it.name} | ${it.expected} | ${it.actual} | ${it.staged} | ${yes(it.ok)} |",
                )
            }
            appendLine("\n## Movies\n")
            appendLine("Matched ${match.titles.size} of $movies (${match.fetched} fetched, ${match.reused} reused).\n")
            match.unmatched.forEach {
                appendLine("- unmatched: old id ${it.movieId}, ${it.imdbId}, ${it.title} (${it.year})")
            }
            match.yearDiffs.forEach {
                appendLine("- year differs > 1: old id ${it.movieId}, old ${it.oldYear}, TMDB ${it.tmdbYear}")
            }
            appendLine("\n## Skipped rows\n")
            if (skipped.isEmpty()) appendLine("None.")
            skipped.forEach { (reason, n) -> appendLine("- $reason: $n") }
            appendLine("\n## Users (everyone imported active; deactivate in admin before launch)\n")
            appendLine(
                "| id | username | permissions | last rating | last login | ${USER_COUNTS.joinToString(" | ")} | ok |",
            )
            appendLine("|---|---|---|---|---|${USER_COUNTS.joinToString("") { "---:|" }}---|")
            users.forEach { u ->
                val counts = USER_COUNTS.joinToString(" | ") { (u.counts[it] ?: 0).toString() }
                val dates = "${u.lastRating?.toLocalDate() ?: "-"} | ${u.lastLogin?.toLocalDate() ?: "-"}"
                appendLine(
                    "| ${u.id} | ${u.username} | ${u.permissions.joinToString()} | $dates | $counts | ${yes(u.ok)} |",
                )
            }
        }

    private fun yes(ok: Boolean) = if (ok) "yes" else "**NO**"

    companion object {
        const val NO_EMOJI =
            "The dump has no emoji at all, so they were lost: dump again with --default-character-set=utf8mb4"

        /** Emoji are outside the basic plane, which is just what MySQL's 3-byte `utf8` can't hold. */
        fun emojiLost(data: LegacyData): Boolean =
            (data.ratings.mapNotNull { it.comment } + data.comments.map { it.text })
                .none { text -> text.any(Char::isSurrogate) }

        val USER_COUNTS = listOf("yes", "no", "unsure", "scores", "reviews", "watches", "want")

        fun build(
            data: LegacyData,
            plan: ImportPlan,
            match: MatchResult,
            dsl: DSLContext,
            duration: Duration,
        ): ImportReport {
            val expected = DumpCounts(data, match.unmatched.map { it.movieId }.toSet(), match.titles)
            val actualUsers = ReadBack.perUser(dsl)
            val lastRatings =
                data.ratings
                    .filter { it.userId != null }
                    .groupBy { it.userId!! }
                    .mapValues { (_, rows) -> rows.mapNotNull { it.lastModified ?: it.created }.maxOrNull() }
            val users =
                data.users.map { u ->
                    val want = expected.perUser(u.id)
                    val got = actualUsers[u.id].orEmpty()
                    UserLine(
                        id = u.id,
                        username = u.username,
                        permissions = plan.permissions.filter { it.userId == u.id }.map { it.permission },
                        lastRating = lastRatings[u.id],
                        lastLogin = data.lastLogins[u.id],
                        counts = got,
                        ok = USER_COUNTS.all { (want[it] ?: 0) == (got[it] ?: 0) },
                    )
                }
            val checks = expected.checks(ReadBack.totals(dsl))
            return ImportReport(duration, data.movies.size, match, checks, users, plan.skipped, emojiLost(data))
        }
    }
}
