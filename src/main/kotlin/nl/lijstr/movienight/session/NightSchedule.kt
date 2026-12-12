package nl.lijstr.movienight.session

import nl.lijstr.platform.jobs.Job
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/** Votes and guests go after a week; the night, chosen title and log stay. */
@Configuration(proxyBeanMethods = false)
class NightSchedule {
    @Bean
    fun jobMovieNightPurge(
        store: NightStore,
        clock: Clock,
    ) = Job("movie-night-purge", "movie-night-purge") { store.purge(OffsetDateTime.now(clock).minus(KEEP)) }

    private companion object {
        val KEEP: Duration = Duration.ofDays(7)
    }
}
