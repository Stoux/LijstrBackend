package nl.lijstr.movienight.calculation

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema

/** "Al gezien?": may a title someone in the room saw come by. Declared strictest first. */
@Schema(enumAsRef = true)
enum class SeenRule(
    @get:JsonValue val code: String,
) {
    /** Nobody in the room saw it. */
    NEW("new"),

    /** Seen is fine when the group liked it (mean ≥ 7.5): a rewatch. */
    GOOD("good"),
    ANY("any"),
}

private const val SHORT_MAX = 105
private const val NORMAL_MAX = 135

/** "Hoe lang?": the longest runtime that fits (under 1u45, under 2u15). Declared strictest first. */
@Schema(enumAsRef = true)
enum class Length(
    @get:JsonValue val code: String,
    val maxMinutes: Int?,
) {
    SHORT("short", SHORT_MAX),
    NORMAL("normal", NORMAL_MAX),
    LONG("long", null),
}

/** "Waar kijken we?". Declared strictest first. */
@Schema(enumAsRef = true)
enum class Where(
    @get:JsonValue val code: String,
) {
    /** Streaming in NL (flatrate) or on a media server someone in the room may use. */
    NOW("now"),
    ANY("any"),
}

/** One person's answers to the quick questions, or the room's combined ones. */
data class Answers(
    val seen: SeenRule = SeenRule.ANY,
    /** Genres you're in the mood for; empty = all. A soft filter. */
    val genres: List<Int> = emptyList(),
    /** Genres you won't watch. A hard rule. */
    val noGenres: List<Int> = emptyList(),
    val length: Length = Length.LONG,
    val where: Where = Where.ANY,
) {
    companion object {
        /** The strictest answer wins: tightest seen rule, length and where; genres and no's add up. */
        fun combine(all: Collection<Answers>): Answers =
            Answers(
                seen = all.minOfOrNull { it.seen } ?: SeenRule.ANY,
                genres = all.flatMap { it.genres }.distinct().sorted(),
                noGenres = all.flatMap { it.noGenres }.distinct().sorted(),
                length = all.minOfOrNull { it.length } ?: Length.LONG,
                where = all.minOfOrNull { it.where } ?: Where.ANY,
            )
    }
}
