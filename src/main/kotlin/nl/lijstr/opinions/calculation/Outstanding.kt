package nl.lijstr.opinions.calculation

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema

/** The seen answer; want-to-see is a separate flag. */
@Schema(enumAsRef = true)
enum class Answer(
    @get:JsonValue val code: String,
) {
    NONE("none"),
    YES("yes"),
    NO("no"),
    UNSURE("unsure"),
    ;

    companion object {
        fun of(code: String?): Answer = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** What Openstaand needs to know about one title on a group list, for the viewer. */
data class OpenTitle(
    val titleId: Long,
    val mine: Answer,
    val wantToSee: Boolean,
    val hasScore: Boolean,
    val noScoreOk: Boolean,
    /** Other visible members who answered yes. */
    val seenBy: Int,
    val groupAverage: Double?,
    val suggested: Boolean = false,
)

data class OpenBuckets(
    val todo: List<OpenTitle>,
    val forYou: List<OpenTitle>,
    val noScore: List<OpenTitle>,
    val notSeen: List<OpenTitle>,
)

data class Filled(
    val pct: Int,
    val open: Int,
    val total: Int,
) {
    /** Under 80 %: the soft gate on taste match, Verwacht and Year in Review. */
    val low: Boolean get() = pct < LOW_BELOW

    /** The dashboard banner "Je loopt N films achter". */
    val behind: Boolean get() = open >= BANNER_FROM

    /** "N achter" next to people in the reviewer pickers. */
    val showBehind: Boolean get() = open >= PICKER_FROM

    companion object {
        const val LOW_BELOW = 80
        const val BANNER_FROM = 5
        const val PICKER_FROM = 20
    }
}

/** Openstaand per group (calculations.md §7) and "% ingevuld" (OPEN-QUESTIONS §37). */
object Outstanding {
    fun buckets(titles: Collection<OpenTitle>): OpenBuckets {
        val bySeen = compareByDescending<OpenTitle> { it.seenBy }.thenByDescending { it.groupAverage ?: -1.0 }
        return OpenBuckets(
            todo = titles.filter { it.mine == Answer.NONE && it.seenBy >= 1 }.sortedWith(bySeen),
            forYou = titles.filter { (it.wantToSee || it.suggested) && it.mine != Answer.YES }.sortedWith(bySeen),
            noScore = titles.filter { it.mine == Answer.YES && !it.hasScore && !it.noScoreOk }.sortedWith(bySeen),
            notSeen = titles.filter { it.mine == Answer.NO || it.mine == Answer.UNSURE }.sortedWith(bySeen),
        )
    }

    /** Share of the group list you answered; everything without an answer is open. */
    fun filled(titles: Collection<OpenTitle>): Filled {
        val open = titles.count { it.mine == Answer.NONE }
        val pct = if (titles.isEmpty()) PERCENT else (PERCENT * (titles.size - open)) / titles.size
        return Filled(pct, open, titles.size)
    }

    private const val PERCENT = 100
}
