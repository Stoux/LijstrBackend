package nl.lijstr.movienight.calculation

/** Where a deck card came from; also its rank: the room's bookmarks first. */
enum class Source(
    val code: String,
) {
    /** On Wil zien of someone in the room. */
    WANTS("wants"),

    /** On the group's list. */
    GROUP("group"),

    /** TMDB trending / popular / top. */
    DISCOVER("discover"),
    ;

    companion object {
        fun of(code: String): Source = entries.first { it.code == code }
    }
}

/** A film that could go in the deck, with what the rules need to know about it and the room. */
data class Candidate(
    val titleId: Long,
    val source: Source,
    val runtime: Int?,
    val genres: List<Int>,
    /** NL flatrate, or on a server someone in the room may use. */
    val watchableNow: Boolean,
    /** How many in the room have it on Wil zien. */
    val wants: Int = 0,
    /** How many in the room saw it. */
    val seenBy: Int = 0,
    /** The group's mean score, for the "good" seen rule. */
    val groupMean: Double? = null,
    /** The room's mean Verwacht; only orders the deck. */
    val expected: Double? = null,
)

/**
 * Deck rules (lijstr-rework.md §5b): hard rules (the seen rule, someone's hard no) always hold;
 * the soft filters (genre, length, where) widen one by one when the strict pool runs dry, so the
 * deck never visibly runs out.
 */
object Deck {
    const val GOOD_ENOUGH = 7.5

    /** Widening steps: 0 all soft filters, 1 without genre, 2 also without length, 3 without where too. */
    const val MAX_WIDENED = 3

    fun hard(
        c: Candidate,
        answers: Answers,
    ): Boolean {
        val seenOk =
            when (answers.seen) {
                SeenRule.NEW -> c.seenBy == 0
                SeenRule.GOOD -> c.seenBy == 0 || (c.groupMean ?: 0.0) >= GOOD_ENOUGH
                SeenRule.ANY -> true
            }
        return seenOk && c.genres.none { it in answers.noGenres }
    }

    fun soft(
        c: Candidate,
        answers: Answers,
        widened: Int,
    ): Boolean {
        val genre = widened >= 1 || answers.genres.isEmpty() || c.genres.any { it in answers.genres }
        val max = answers.length.maxMinutes
        val length = widened >= 2 || max == null || c.runtime == null || c.runtime <= max
        val where = widened >= MAX_WIDENED || answers.where == Where.ANY || c.watchableNow
        return genre && length && where
    }

    /** Best first: source, then most wanted, then Verwacht, then id so everyone gets the same order. */
    val ORDER: Comparator<Candidate> =
        compareBy<Candidate> { it.source.ordinal }
            .thenByDescending { it.wants }
            .thenByDescending { it.expected ?: 0.0 }
            .thenBy { it.titleId }

    /**
     * The next [size] cards after [dealt], widening from [widened] as needed. Returns the cards and
     * the widening reached; fewer than [size] cards means even fully widened there's nothing left.
     */
    fun next(
        candidates: Collection<Candidate>,
        answers: Answers,
        dealt: Set<Long>,
        widened: Int,
        size: Int,
    ): Pair<List<Candidate>, Int> {
        val open = candidates.filter { it.titleId !in dealt && hard(it, answers) }
        val out = mutableListOf<Candidate>()
        var level = widened
        while (true) {
            val taken = out.mapTo(mutableSetOf()) { it.titleId }
            out +=
                open.filter { it.titleId !in taken && soft(it, answers, level) }.sortedWith(ORDER).take(size - out.size)
            if (out.size >= size || level >= MAX_WIDENED) break
            level++
        }
        return out to level
    }
}
