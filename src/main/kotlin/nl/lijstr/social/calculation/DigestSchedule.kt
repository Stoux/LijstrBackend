package nl.lijstr.social.calculation

import com.fasterxml.jackson.annotation.JsonValue
import java.time.LocalDate

private const val WEEK = 7L
private const val FOUR_WEEKS = 28L

enum class DigestInterval(
    @get:JsonValue val code: String,
    /** Rest between two digests; monthly ones land on a day of the month anyway. */
    val days: Long,
) {
    WEEKLY("weekly", WEEK),
    FORTNIGHTLY("fortnightly", 2 * WEEK),
    MONTHLY("monthly", FOUR_WEEKS),
    OFF("off", 0),
    ;

    companion object {
        fun of(code: String?): DigestInterval = entries.firstOrNull { it.code == code } ?: FORTNIGHTLY
    }
}

/** The digest's sections in mail order (OPEN-QUESTIONS 31); empty ones drop. */
enum class DigestSection {
    YOURS,
    BEHIND,
    GROUP,
    SERIES,
}

/** When a digest goes out: on your day, once the interval has passed since the last one. */
object DigestSchedule {
    const val DEFAULT_WEEKDAY = 1
    private const val MONTH_DAY_MAX = 28

    /**
     * [day]: ISO weekday 1-7 for weekly / fortnightly, day of month 1-28 for monthly; null = Monday
     * or the 1st. Fortnightly waits for its day at least 13 days after the last digest.
     */
    fun isDue(
        interval: DigestInterval,
        day: Int?,
        lastSent: LocalDate?,
        today: LocalDate,
    ): Boolean {
        if (interval == DigestInterval.OFF) return false
        val onDay =
            if (interval == DigestInterval.MONTHLY) {
                today.dayOfMonth == (day ?: 1).coerceIn(1, MONTH_DAY_MAX)
            } else {
                today.dayOfWeek.value == (day ?: DEFAULT_WEEKDAY)
            }
        val rested = lastSent == null || !lastSent.plusDays(interval.days - 1).isAfter(today)
        return onDay && rested
    }

    /** Sections with content, in mail order; no sections = no mail. */
    fun sections(filled: Map<DigestSection, Boolean>): List<DigestSection> =
        DigestSection.entries.filter { filled.getOrDefault(it, false) }
}
