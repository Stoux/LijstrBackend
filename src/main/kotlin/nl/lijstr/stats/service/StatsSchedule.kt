package nl.lijstr.stats.service

import nl.lijstr.platform.jobs.Job
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Year in Review snapshots: nightly through December, frozen on 1 January. */
@Configuration(proxyBeanMethods = false)
class StatsSchedule {
    @Bean
    fun jobYirSnapshots(
        yir: YirService,
        stats: StatsService,
    ) = Job("yir-snapshots", "yir") { yir.nightly(stats.today()) }
}
