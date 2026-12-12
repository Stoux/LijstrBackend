package nl.lijstr.catalog.jobs

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled

/**
 * The nightly catalog jobs, in order: IMDb datasets, TMDB refresh, episodes, TVmaze, MDBList. On in
 * prod, off under `local` unless `LIJSTR_JOBS_ENABLED=true`; the cron expressions are properties.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class CatalogSchedule(
    private val runs: JobRuns,
    private val imdb: ImdbRatingsJob,
    private val tmdb: TmdbRefreshJob,
    private val episodes: EpisodeSyncJob,
    private val tvmaze: TvmazeJob,
    private val mdblist: MdbListJob,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.imdb}", zone = ZONE)
    fun imdbRatings() {
        runs.record("imdb-ratings") { imdb.run() }
    }

    @Scheduled(cron = "\${lijstr.jobs.cron.tmdb}", zone = ZONE)
    fun tmdbRefresh() {
        runs.record("tmdb-refresh") { tmdb.run() }
        runs.record("tmdb-episodes") { episodes.run() }
    }

    @Scheduled(cron = "\${lijstr.jobs.cron.tvmaze}", zone = ZONE)
    fun tvmazeDates() {
        runs.record("tvmaze-dates") { tvmaze.run() }
    }

    @Scheduled(cron = "\${lijstr.jobs.cron.mdblist}", zone = ZONE)
    fun mdblistScores() {
        runs.record("mdblist-scores") { mdblist.run() }
    }

    private companion object {
        const val ZONE = "Europe/Amsterdam"
    }
}
