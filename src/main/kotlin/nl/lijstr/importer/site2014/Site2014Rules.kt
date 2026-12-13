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

/** What a line becomes ([kind] names it in the report). */
data class Plan2014(
    val kind: String,
    /** `yes` / `no`; null = nothing. */
    val answer: String?,
    /** Season number to state (`all`, `some`, `unsure`). */
    val seasons: Map<Int, String> = emptyMap(),
    val hint: String? = null,
    val startScore: BigDecimal? = null,
    val review: String? = null,
)

/**
 * The 2014 site's series lines in v3 terms (import-mapping.md "2014 site", Leon 13 Dec): gezien → all
 * seasons of then, tot S{n} → 1..n, op TV → `some`, J + ? → `unsure`, nee → `no`, `/` (NNI, "nog niet
 * ingevuld") → nothing. The symbol score is only a hint for "Nog een cijfer"; the comment is the
 * show review.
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
        val review = row.comment.trim().takeIf { it.isNotEmpty() }
        return when (row.gezien) {
            "J" -> {
                seen(row, show).copy(review = review, hint = hint(row.rating), startScore = startScore(row.rating))
            }

            "N" -> {
                Plan2014(NOT_SEEN, "no", review = review)
            }

            else -> {
                Plan2014(NNI, null)
            }
        }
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
        val all = (1..show.seasons)
        return when {
            upto != null && upto >= show.seasons -> Plan2014(SEEN_ALL, "yes", all.associateWith { "all" })
            upto != null -> Plan2014(SEEN_UPTO, "yes", (1..upto).associateWith { "all" })
            row.season.trim() == "TV" -> Plan2014(ON_TV, "yes", all.associateWith { "some" })
            else -> Plan2014(SEEN_UNSURE, "yes", all.associateWith { "unsure" })
        }
    }
}
