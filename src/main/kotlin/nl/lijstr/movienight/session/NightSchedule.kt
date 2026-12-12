package nl.lijstr.movienight.session

import nl.lijstr.platform.jobs.JobRuns
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/** Votes and guests go after a week; the night, chosen title and log stay. Same switch as the other jobs. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class NightSchedule(
    private val runs: JobRuns,
    private val store: NightStore,
    private val clock: Clock,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.movie-night-purge}", zone = "Europe/Amsterdam")
    fun purge() {
        runs.record("movie-night-purge") { store.purge(OffsetDateTime.now(clock).minus(KEEP)) }
    }

    private companion object {
        val KEEP: Duration = Duration.ofDays(7)
    }
}
