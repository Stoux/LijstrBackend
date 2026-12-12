package nl.lijstr.opinions.series

import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.BehindNudge
import nl.lijstr.opinions.SeriesNudge
import nl.lijstr.opinions.SocialReads
import nl.lijstr.opinions.calculation.NudgeFacts
import nl.lijstr.opinions.calculation.SeriesNudgeRules
import nl.lijstr.platform.jobs.JobRuns
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Progresses
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.IsoFields

/** The daily look at everyone's shows, plus the weekly "Je loopt achter"; social turns these into inbox items. */
@Service
class SeriesNudges(
    private val watches: EpisodeWatches,
    private val progress: SeriesProgress,
    private val scoring: ShowScoring,
    private val reads: SocialReads,
    private val users: UserDirectory,
    private val events: ApplicationEventPublisher,
) {
    /** Counts of what it published, for the job log. */
    fun run(today: LocalDate = progress.today()): Map<String, Any> {
        val watchers = watches.watchers()
        val nudges =
            watchers.values
                .flatten()
                .toSet()
                .chunked(CHUNK)
                .sumOf { shows -> nudge(watchers, shows.toSet(), today) }
        val behind = if (today.dayOfWeek == DayOfWeek.MONDAY) behind(users.activeIds(), today) else 0
        return mapOf("nudges" to nudges, "behind" to behind)
    }

    private fun nudge(
        watchers: Map<Long, Set<Long>>,
        shows: Set<Long>,
        today: LocalDate,
    ): Int {
        val users = watchers.filterValues { mine -> mine.any { it in shows } }.keys
        val facts = progress.facts(shows)
        val people = progress.of(users, shows).filterKeys { (userId, titleId) -> titleId in watchers[userId].orEmpty() }
        val scores = scoring.of(users, facts, today)
        val hits =
            people.flatMap { (key, person) ->
                val show = facts.getValue(key.second)
                val nudge =
                    NudgeFacts(
                        key.second,
                        person.progress.status,
                        person.progress.last,
                        person.progress.lastAt,
                        show.episodes,
                        Progresses.seenIds(show, person.viewing),
                        scores[key]?.seasonRatings?.keys.orEmpty(),
                    )
                SeriesNudgeRules.of(nudge, today, AMSTERDAM).map { key to it }
            }
        hits.forEach { (key, hit) ->
            events.publishEvent(SeriesNudge(key.first, key.second, hit.kind, hit.episodeId, hit.season, hit.key))
        }
        return hits.size
    }

    private fun behind(
        users: Set<Long>,
        today: LocalDate,
    ): Int {
        val week = "${today.get(IsoFields.WEEK_BASED_YEAR)}-W${today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}"
        val behind = users.map { it to reads.behind(it, POSTERS) }.filter { it.second.open >= BEHIND_MIN }
        behind.forEach { (userId, it) ->
            events.publishEvent(BehindNudge(userId, it.open, it.titleIds, "behind:$week"))
        }
        return behind.size
    }

    companion object {
        /** "Je loopt achter" from this many open titles on (OPEN-QUESTIONS 26). */
        const val BEHIND_MIN = 5
        const val POSTERS = 6
        private const val CHUNK = 200
        private val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class SeriesNudgeSchedule(
    private val runs: JobRuns,
    private val nudges: SeriesNudges,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.nudges}", zone = "Europe/Amsterdam")
    fun nudge() {
        runs.record("series-nudges") { nudges.run() }
    }
}
