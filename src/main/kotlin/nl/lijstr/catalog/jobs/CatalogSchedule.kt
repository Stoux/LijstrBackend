package nl.lijstr.catalog.jobs

import nl.lijstr.platform.jobs.Job
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The nightly catalog jobs: IMDb datasets, TMDB refresh then episodes, TVmaze, MDBList. On in
 * prod, off under `local` unless `LIJSTR_JOBS_ENABLED=true`; the cron expressions are properties.
 */
@Configuration(proxyBeanMethods = false)
class CatalogSchedule {
    @Bean
    fun jobImdbRatings(imdb: ImdbRatingsJob) = Job("imdb-ratings", "imdb") { imdb.run() }

    @Bean
    fun jobTmdbRefresh(tmdb: TmdbRefreshJob) = Job("tmdb-refresh", "tmdb", then = "tmdb-episodes") { tmdb.run() }

    @Bean
    fun jobTmdbEpisodes(episodes: EpisodeSyncJob) = Job("tmdb-episodes", null) { episodes.run() }

    @Bean
    fun jobTvmazeDates(tvmaze: TvmazeJob) = Job("tvmaze-dates", "tvmaze") { tvmaze.run() }

    @Bean
    fun jobMdblistScores(mdblist: MdbListJob) = Job("mdblist-scores", "mdblist") { mdblist.run() }
}
