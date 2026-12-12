package nl.lijstr.stats.service

import nl.lijstr.platform.jobs.JobRuns
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled

/** Year in Review snapshots: nightly through December, frozen on 1 January. Same switch as the other jobs. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class StatsSchedule(
    private val runs: JobRuns,
    private val yir: YirService,
    private val stats: StatsService,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.yir}", zone = "Europe/Amsterdam")
    fun yearInReview() {
        runs.record("yir-snapshots") { yir.nightly(stats.today()) }
    }
}
