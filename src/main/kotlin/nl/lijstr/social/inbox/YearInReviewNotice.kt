package nl.lijstr.social.inbox

import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.jobs.JobRuns
import nl.lijstr.social.calculation.InboxKind
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate

/** "Je jaar staat klaar" for everyone, once a year; until stats announces it, on a fixed day. */
@Service
class YearInReviewNotice(
    private val notifier: Notifier,
    private val users: UserDirectory,
) {
    fun send(year: Int): Map<String, Any> {
        val people = users.activeIds()
        people.forEach {
            notifier.notify(
                Notice(it, InboxKind.YIR_READY, null, null, mapOf("year" to year), "yir:$year", once = true),
            )
        }
        return mapOf("people" to people.size)
    }
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class YearInReviewSchedule(
    private val runs: JobRuns,
    private val notice: YearInReviewNotice,
    private val clock: Clock,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.yir-ready}", zone = "Europe/Amsterdam")
    fun announce() {
        runs.record("yir-ready") { notice.send(LocalDate.now(clock).year) }
    }
}
