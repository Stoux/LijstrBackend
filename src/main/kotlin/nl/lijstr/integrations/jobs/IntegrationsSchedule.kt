package nl.lijstr.integrations.jobs

import nl.lijstr.integrations.library.LibrarySync
import nl.lijstr.integrations.playback.PlaybackPoll
import nl.lijstr.platform.jobs.JobRuns
import nl.lijstr.platform.jooq.Tables.WEBHOOK_EVENT
import org.jooq.DSLContext
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Integration jobs: nightly library scan, webhook log cleanup and the playback poll. Same switch as
 * the catalog jobs. The poll runs every 10 minutes and isn't recorded in `job_run` (it'd bury the
 * admin list); failures are logged per connection.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class IntegrationsSchedule(
    private val runs: JobRuns,
    private val library: LibrarySync,
    private val poll: PlaybackPoll,
    private val retention: WebhookRetention,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.library-sync}", zone = ZONE)
    fun librarySync() {
        runs.record("library-sync") { library.syncAll() }
    }

    @Scheduled(cron = "\${lijstr.jobs.cron.webhook-retention}", zone = ZONE)
    fun webhookRetention() {
        runs.record("webhook-retention") { retention.run() }
    }

    @Scheduled(cron = "\${lijstr.jobs.cron.playback-poll}", zone = ZONE)
    fun playbackPoll() {
        poll.pollAll()
    }

    private companion object {
        const val ZONE = "Europe/Amsterdam"
    }
}

/** `webhook_event` is a debugging aid, kept 14 days. */
@Component
class WebhookRetention(
    private val dsl: DSLContext,
) {
    fun run(): Map<String, Any> {
        val cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusDays(KEEP_DAYS)
        return mapOf("deleted" to dsl.deleteFrom(WEBHOOK_EVENT).where(WEBHOOK_EVENT.RECEIVED_AT.lt(cutoff)).execute())
    }

    private companion object {
        const val KEEP_DAYS = 14L
    }
}
