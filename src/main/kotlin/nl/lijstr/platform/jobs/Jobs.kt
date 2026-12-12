package nl.lijstr.platform.jobs

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.scheduling.annotation.SchedulingConfigurer
import org.springframework.scheduling.config.CronTask
import org.springframework.scheduling.config.ScheduledTaskRegistrar
import org.springframework.scheduling.support.CronTrigger
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * A recorded background job: it shows in the admin job list, an admin can start it by hand, and
 * with a [cronKey] it runs on `lijstr.jobs.cron.<cronKey>` while `lijstr.jobs.enabled`. [then]
 * runs right after it on the schedule (TMDB episodes after the refresh). Modules declare these as
 * beans; the counts [run] returns become the run's summary.
 */
class Job(
    val name: String,
    val cronKey: String?,
    val then: String? = null,
    val run: () -> Map<String, Any>,
)

/** One run at a time per job, whether the schedule or an admin starts it. */
@Component
class Jobs(
    all: List<Job>,
    private val runs: JobRuns,
    private val env: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val byName = all.associateBy { it.name }
    private val running = ConcurrentHashMap.newKeySet<String>()

    fun all(): List<Job> = byName.values.sortedBy { it.name }

    fun find(name: String): Job? = byName[name]

    fun isRunning(name: String): Boolean = name in running

    /** The cron expression a job runs on, null for jobs that only run after another or by hand. */
    fun cron(job: Job): String? = job.cronKey?.let { env.getProperty("lijstr.jobs.cron.$it") }

    /** On the schedule: the job, then whatever follows it. Skipped while it's already running. */
    fun scheduled(name: String) {
        if (!tryRun(name)) log.info("Job {} still running, skipped", name)
        byName[name]?.then?.let(::scheduled)
    }

    /** By hand: the run id right away, the work on a virtual thread; null when it's already running. */
    fun start(name: String): Long? =
        claim(name)?.let { job ->
            val id = runs.begin(name)
            Thread.ofVirtual().name("job-$name").start {
                try {
                    runs.complete(id, name, job.run)
                } finally {
                    running.remove(name)
                }
            }
            id
        }

    private fun tryRun(name: String): Boolean {
        val job = claim(name) ?: return false
        try {
            runs.record(name, job.run)
        } finally {
            running.remove(name)
        }
        return true
    }

    /** The job, marked running; null when unknown or already running. */
    private fun claim(name: String): Job? = byName[name]?.takeIf { running.add(name) }
}

/** Puts every job with a cron key on the scheduler (Amsterdam time). Off in tests and locally by default. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class JobSchedule(
    private val jobs: Jobs,
) : SchedulingConfigurer {
    override fun configureTasks(registrar: ScheduledTaskRegistrar) {
        jobs.all().forEach { job ->
            jobs.cron(job)?.let { cron ->
                registrar.addCronTask(CronTask({ jobs.scheduled(job.name) }, CronTrigger(cron, ZONE)))
            }
        }
    }

    private companion object {
        val ZONE: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
