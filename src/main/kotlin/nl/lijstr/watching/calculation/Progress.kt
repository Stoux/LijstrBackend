package nl.lijstr.watching.calculation

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.math.roundToInt

/** An episode in the show's effective order. */
data class EpisodeRef(
    val id: Long,
    val season: Int,
    val number: Int,
    val airDate: LocalDate?,
) {
    val special: Boolean get() = season == 0
}

@Schema(enumAsRef = true)
enum class SeasonStateKind(
    @get:JsonValue val code: String,
) {
    ALL("all"),
    UPTO("upto"),
    SOME("some"),
    UNSURE("unsure"),
    ;

    companion object {
        fun of(code: String): SeasonStateKind = entries.first { it.code == code }
    }
}

/** Bulk entry for one season: all, episodes 1..[upto], or vague (some / don't know). */
data class SeasonState(
    val season: Int,
    val kind: SeasonStateKind,
    val upto: Int? = null,
) {
    val vague: Boolean get() = kind == SeasonStateKind.SOME || kind == SeasonStateKind.UNSURE
}

@Schema(enumAsRef = true)
enum class ShowStatus(
    @get:JsonValue val code: String,
) {
    WATCHING("watching"),
    STOPPED("stopped"),
    ARCHIVED("archived"),
    FINISHED("finished"),

    /** Derived only: behind and quiet for a while, "kijk je nog?". */
    ASKED("asked"),
    ;

    companion object {
        fun of(code: String?): ShowStatus? = entries.firstOrNull { it.code == code }
    }
}

@Schema(enumAsRef = true)
enum class Tier(
    @get:JsonValue val code: String,
) {
    NONE("none"),
    STARTED("started"),
    PCT("pct"),
    DONE("done"),
    PARTIAL("partial"),
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Ep(
    val id: Long,
    val s: Int,
    val e: Int,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Progress(
    /** "S2E5", "38%", "✓", "losse afl." or "?", with "~" in front and " + ?" after; null = not started. */
    val text: String?,
    val pct: Int,
    val tier: Tier,
    val status: ShowStatus?,
    val statusSet: Boolean,
    val seen: Int,
    val aired: Int,
    val last: Ep?,
    val next: Ep?,
    val lastAt: OffsetDateTime?,
)

/** What one person has of one show. */
data class Viewing(
    val watched: Set<Long>,
    val states: List<SeasonState> = emptyList(),
    val statusSet: ShowStatus? = null,
    val lastAt: OffsetDateTime? = null,
    val includeSpecials: Boolean = false,
)

data class ShowFacts(
    /** Every episode in effective order. */
    val episodes: List<EpisodeRef>,
    val running: Boolean,
    val anthology: Boolean = false,
)

/** Progress, tiers, status and Up next per person per show (calculations.md §6). */
object Progresses {
    /** Quiet longer than this while behind = "gestopt?" (Leon, 10 Dec). */
    const val QUIET_MONTHS = 3L
    private const val STARTED_BELOW = 15
    private const val PERCENT = 100.0

    fun of(
        show: ShowFacts,
        viewing: Viewing,
        today: LocalDate,
    ): Progress {
        val counted = counted(show, viewing, today)
        val vague =
            viewing.states
                .filter { it.vague }
                .map { it.season }
                .toSet()
        val known = counted.filter { it.season !in vague }
        val seen = seenIds(show, viewing)
        val seenEps = known.filter { it.id in seen }
        val some = viewing.states.any { it.kind == SeasonStateKind.SOME }
        val unsure = viewing.states.any { it.kind == SeasonStateKind.UNSURE }
        val pct = if (counted.isEmpty()) 0 else (PERCENT * seenEps.size / counted.size).roundToInt()
        val done = known.isNotEmpty() && seenEps.size == known.size && vague.isEmpty()
        val status = viewing.statusSet ?: derived(show, viewing, seenEps.isEmpty(), done, today)
        return Progress(
            text = text(known, seenEps, some, unsure, done, show.anthology),
            pct = pct,
            tier = tier(seenEps.isEmpty(), vague.isNotEmpty(), done, pct),
            status = status,
            statusSet = viewing.statusSet != null,
            seen = seenEps.size,
            aired = counted.size,
            last = seenEps.lastOrNull()?.ep(),
            next = if (status == ShowStatus.WATCHING) known.firstOrNull { it.id !in seen }?.ep() else null,
            lastAt = viewing.lastAt,
        )
    }

    /** Aired episodes that count: specials only when included. */
    fun counted(
        show: ShowFacts,
        viewing: Viewing,
        today: LocalDate,
    ): List<EpisodeRef> =
        show.episodes.filter { ep ->
            val aired = ep.airDate?.let { !it.isAfter(today) } ?: false
            aired && (viewing.includeSpecials || !ep.special)
        }

    /** Watched episodes plus what `all` / `upto` season states cover. */
    fun seenIds(
        show: ShowFacts,
        viewing: Viewing,
    ): Set<Long> {
        val covered =
            viewing.states.flatMap { state ->
                when (state.kind) {
                    SeasonStateKind.ALL -> {
                        show.episodes.filter { it.season == state.season }
                    }

                    SeasonStateKind.UPTO -> {
                        show.episodes.filter {
                            it.season == state.season &&
                                it.number <= (state.upto ?: 0)
                        }
                    }

                    else -> {
                        emptyList()
                    }
                }
            }
        return viewing.watched + covered.map { it.id }
    }

    /** Seen share per season, 0-100. */
    fun seasonPct(
        show: ShowFacts,
        viewing: Viewing,
        today: LocalDate,
    ): Map<Int, Int> {
        val seen = seenIds(show, viewing)
        return counted(show, viewing.copy(includeSpecials = true), today)
            .groupBy { it.season }
            .mapValues { (_, eps) -> (PERCENT * eps.count { it.id in seen } / eps.size).roundToInt() }
    }

    private fun text(
        known: List<EpisodeRef>,
        seen: List<EpisodeRef>,
        some: Boolean,
        unsure: Boolean,
        done: Boolean,
        anthology: Boolean,
    ): String? =
        when {
            seen.isNotEmpty() -> {
                val core =
                    when {
                        done -> "✓"
                        !anthology && known.take(seen.size) == seen -> "S${seen.last().season}E${seen.last().number}"
                        else -> "${(PERCENT * seen.size / known.size).roundToInt()}%"
                    }
                (if (some) "~" else "") + core + (if (unsure) " + ?" else "")
            }

            some -> {
                "losse afl." + if (unsure) " + ?" else ""
            }

            unsure -> {
                "?"
            }

            else -> {
                null
            }
        }

    private fun tier(
        nothing: Boolean,
        vague: Boolean,
        done: Boolean,
        pct: Int,
    ): Tier =
        when {
            nothing && vague -> Tier.PARTIAL
            nothing -> Tier.NONE
            done -> Tier.DONE
            pct < STARTED_BELOW -> Tier.STARTED
            else -> Tier.PCT
        }

    private fun derived(
        show: ShowFacts,
        viewing: Viewing,
        nothing: Boolean,
        done: Boolean,
        today: LocalDate,
    ): ShowStatus? {
        val recent = viewing.lastAt?.toLocalDate()?.isAfter(today.minusMonths(QUIET_MONTHS)) ?: false
        return when {
            nothing -> null
            done && show.running -> ShowStatus.WATCHING
            done -> ShowStatus.FINISHED
            recent -> ShowStatus.WATCHING
            else -> ShowStatus.ASKED
        }
    }

    private fun EpisodeRef.ep() = Ep(id, season, number)
}
