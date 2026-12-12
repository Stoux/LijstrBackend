package nl.lijstr.admin.jobs

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jobs.Jobs
import nl.lijstr.platform.jooq.Tables.JOB_RUN
import nl.lijstr.platform.jooq.tables.records.JobRunRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.time.Duration
import java.time.OffsetDateTime

data class JobRunView(
    val id: Long,
    val status: String,
    val startedAt: OffsetDateTime,
    val finishedAt: OffsetDateTime?,
    val durationMs: Long?,
    val summary: Map<String, Any?>?,
    val error: String?,
)

data class JobView(
    val name: String,
    /** Null for jobs that only run after another one or by hand. */
    val cron: String?,
    val running: Boolean,
    val last: JobRunView?,
    val recent: List<JobRunView>,
)

data class RunStarted(
    val runId: Long,
)

/** The job list ("Jobs") with the last runs, and "nu draaien". */
@RestController
@Tag(name = "admin")
class JobController(
    private val currentUsers: CurrentUsers,
    private val jobs: Jobs,
    private val db: DSLContext,
    private val audit: AuditLog,
) {
    private val json = jacksonObjectMapper()

    @GetMapping("/admin/jobs")
    @Operation(operationId = "adminJobs", summary = "Every job with its schedule and last five runs")
    fun list(): List<JobView> {
        currentUsers.requirePermission(Permission.ADMIN)
        val all = jobs.all()
        val rank =
            DSL.rowNumber().over(
                DSL.partitionBy(JOB_RUN.JOB).orderBy(JOB_RUN.STARTED_AT.desc(), JOB_RUN.ID.desc()),
            )
        val recent =
            db
                .select(JOB_RUN.asterisk(), rank.`as`("rank"))
                .from(JOB_RUN)
                .where(JOB_RUN.JOB.`in`(all.map { it.name }))
                .asTable("recent")
        val runs =
            db
                .selectFrom(recent)
                .where(recent.field("rank", Int::class.java)!!.le(RECENT))
                .fetch { it.into(JOB_RUN) }
                .groupBy { it.job!! }
                .mapValues { (_, rs) -> rs.sortedByDescending { it.id }.map(::view) }
        return all.map { job ->
            val mine = runs[job.name].orEmpty()
            JobView(job.name, jobs.cron(job), jobs.isRunning(job.name), mine.firstOrNull(), mine)
        }
    }

    @PostMapping("/admin/jobs/{name}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    // No transaction: the run's row must be committed before the background thread finishes it.
    @Operation(operationId = "adminRunJob", summary = "Start a job now in the background; 409 while it runs")
    fun run(
        @PathVariable name: String,
    ): RunStarted {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        if (jobs.find(name) == null) throw ApiException(ErrorCode.NOT_FOUND)
        val id = jobs.start(name) ?: throw ApiException(ErrorCode.CONFLICT)
        audit.record(admin.id, "job.run", AuditTarget("job", id), after = mapOf("job" to name))
        return RunStarted(id)
    }

    private fun view(r: JobRunRecord) =
        JobRunView(
            id = r.id!!,
            status = r.status!!,
            startedAt = r.startedAt!!,
            finishedAt = r.finishedAt,
            durationMs = r.finishedAt?.let { Duration.between(r.startedAt, it).toMillis() },
            summary = r.summary?.let { json.readValue<Map<String, Any?>>(it.data()) },
            error = r.error,
        )

    private companion object {
        const val RECENT = 5
    }
}
