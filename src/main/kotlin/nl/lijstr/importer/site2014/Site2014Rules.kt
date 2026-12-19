package nl.lijstr.importer.site2014

import java.math.BigDecimal
import java.math.RoundingMode

/** A show on the 2014 site: its own number, the IMDb id from its link, its season count back then. */
data class Show2014(
    val number: Int,
    val imdbId: String,
    val seasons: Int,
)

/** One person's line for a show: `gezien` J / N / `/`, `season` n / TV / ?, `rating` 0, 1-11 or 99. */
data class Row2014(
    val person: String,
    val show: Int,
    val gezien: String,
    val season: String,
    val rating: Int,
    val comment: String,
)

/** What a line becomes: one hint card ([kind] names it in the report). */
data class Plan2014(
    val kind: String,
    /** `yes` / `no`; null = not filled in. */
    val seen: String? = null,
    /** `all`, `upto` (seasons 1..[upto]), `tv` or `unsure`. */
    val progress: String? = null,
    val upto: Int? = null,
    /** The show's season count back then. */
    val seasons: Int? = null,
    val hint: String? = null,
    val startScore: BigDecimal? = null,
    val comment: String? = null,
) {
    /** An NNI line with nothing on it. */
    val empty: Boolean get() = seen == null && hint == null && comment == null
}

/**
 * The 2014 site's series lines (import-mapping.md "2014 site"). Leon, 13 Dec: the data is too old to
 * lead, so the whole line (gezien J / N, how far, symbol score, comment) is only a hint card ("In 2014:
 * t/m S3 · ++"), never your answer, progress or review. The symbol also starts the score input.
 */
object Site2014Rules {
    /** Rating 1..11 in half steps (Leon, checked against the dump). */
    val SYMBOLS = listOf("---", "---/--", "--", "--/-", "-", "+/-", "+", "+/++", "++", "++/+++", "+++")
    const val NO_IDEA = 99
    private const val STEP = 0.9

    const val NNI = "nni"
    const val SEEN_ALL = "gezien"
    const val SEEN_UPTO = "tot S{n}"
    const val ON_TV = "op TV"
    const val SEEN_UNSURE = "gezien, ?"
    const val NOT_SEEN = "nee"

    fun plan(
        row: Row2014,
        show: Show2014,
    ): Plan2014 {
        val base =
            when (row.gezien) {
                "J" -> seen(row, show)
                "N" -> Plan2014(NOT_SEEN, "no", seasons = show.seasons)
                else -> Plan2014(NNI)
            }
        return base.copy(
            hint = hint(row.rating),
            startScore = startScore(row.rating),
            comment = row.comment.trim().takeIf { it.isNotEmpty() },
        )
    }

    /** The shows worth importing: at least one line that says something else than "nee". */
    fun wanted(
        shows: List<Show2014>,
        rows: List<Row2014>,
    ): Set<Int> {
        val byNumber = shows.associateBy { it.number }
        return rows
            .filter { row -> byNumber[row.show]?.let { plan(row, it) }?.let { !it.empty && it.seen != "no" } ?: false }
            .mapTo(mutableSetOf()) { it.show }
    }

    /** "In 2014: ++"; "?" for the don't-know score. */
    fun hint(rating: Int): String? =
        when (rating) {
            in 1..SYMBOLS.size -> SYMBOLS[rating - 1]
            NO_IDEA -> "?"
            else -> null
        }

    /** Where the score input starts: 1 → 1.0, 11 → 10.0. */
    fun startScore(rating: Int): BigDecimal? =
        when (rating) {
            in 1..SYMBOLS.size -> BigDecimal.valueOf(1 + (rating - 1) * STEP).setScale(1, RoundingMode.HALF_UP)
            else -> null
        }

    private fun seen(
        row: Row2014,
        show: Show2014,
    ): Plan2014 {
        val upto = row.season.trim().toIntOrNull()
        val seen = Plan2014(SEEN_UNSURE, "yes", "unsure", seasons = show.seasons)
        return when {
            upto != null && upto >= show.seasons -> seen.copy(kind = SEEN_ALL, progress = "all")
            upto != null -> seen.copy(kind = SEEN_UPTO, progress = "upto", upto = upto)
            row.season.trim() == "TV" -> seen.copy(kind = ON_TV, progress = "tv")
            else -> seen
        }
    }
}
