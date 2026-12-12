package nl.lijstr.opinions.calculation

import nl.lijstr.watching.calculation.Ep
import nl.lijstr.watching.calculation.EpisodeRef
import nl.lijstr.watching.calculation.ShowStatus
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** What the daily check knows about one person and one show. */
data class NudgeFacts(
    val titleId: Long,
    val status: ShowStatus?,
    val last: Ep?,
    val lastAt: OffsetDateTime?,
    /** Every episode in effective order. */
    val episodes: List<EpisodeRef>,
    val seen: Set<Long>,
    val ratedSeasons: Set<Int>,
)

data class NudgeHit(
    /** new_episode, new_season, reminder_quiet, reminder_season */
    val kind: String,
    val episodeId: Long?,
    val season: Int?,
    /** The same every day for the same thing, so it's told once. */
    val key: String,
)

/**
 * Inbox nudges for series (OPEN-QUESTIONS 26): an episode out today for a show you follow, a new
 * season of one you stopped or archived, "Gestopt bij S7E21?" once a show went quiet, and a
 * season you just finished without a score.
 */
object SeriesNudgeRules {
    /** A season counts as just finished when its last watch is at most this old. */
    const val FRESH_DAYS = 7L
    private val PAUSED = setOf(ShowStatus.STOPPED, ShowStatus.ARCHIVED)

    fun of(
        facts: NudgeFacts,
        today: LocalDate,
        zone: ZoneId,
    ): List<NudgeHit> {
        val id = facts.titleId
        val out = facts.episodes.filter { !it.special && it.airDate == today }
        val paused = facts.status in PAUSED
        return listOfNotNull(
            out.firstOrNull()?.takeIf { !paused }?.let { NudgeHit("new_episode", it.id, it.season, "ep:$id:$today") },
            out.firstOrNull { it.number == 1 }?.takeIf { paused }?.let {
                NudgeHit("new_season", it.id, it.season, "season-new:$id:${it.season}")
            },
            facts.last
                ?.takeIf {
                    facts.status == ShowStatus.ASKED
                }?.let { NudgeHit("reminder_quiet", it.id, it.s, "quiet:$id:${it.id}") },
            seasonDone(facts, today, zone)?.let { NudgeHit("reminder_season", null, it, "season-done:$id:$it") },
        )
    }

    private fun seasonDone(
        facts: NudgeFacts,
        today: LocalDate,
        zone: ZoneId,
    ): Int? {
        val last = facts.last?.takeIf { it.s > 0 }
        val recent =
            facts.lastAt
                ?.atZoneSameInstant(zone)
                ?.toLocalDate()
                ?.let { !it.isBefore(today.minusDays(FRESH_DAYS)) } ==
                true
        val season = facts.episodes.filter { it.season == last?.s }
        val complete =
            season.isNotEmpty() &&
                season.all { ep -> ep.airDate?.let { !it.isAfter(today) } == true && ep.id in facts.seen }
        return last?.s?.takeIf { recent && complete && it !in facts.ratedSeasons }
    }
}
