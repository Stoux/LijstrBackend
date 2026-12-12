package nl.lijstr.integrations.jobs

import nl.lijstr.integrations.library.LibrarySync
import nl.lijstr.integrations.playback.PlaybackPoll
import nl.lijstr.platform.jobs.Job
import nl.lijstr.platform.jooq.Tables.WEBHOOK_EVENT
import org.jooq.DSLContext
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Integration jobs for the admin list and the scheduler: nightly library scan, webhook log cleanup. */
@Configuration(proxyBeanMethods = false)
class IntegrationsJobs {
    @Bean
    fun jobLibrarySync(library: LibrarySync) = Job("library-sync", "library-sync") { library.syncAll() }

    @Bean
    fun jobWebhookRetention(retention: WebhookRetention) =
        Job("webhook-retention", "webhook-retention") { retention.run() }
}

/**
 * The playback poll, every 10 minutes under the same switch as the other jobs. Not a recorded
 * [Job] (it'd bury the admin list); failures are logged per connection.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class IntegrationsSchedule(
    private val poll: PlaybackPoll,
) {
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
