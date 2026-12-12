package nl.lijstr.platform.jobs

import nl.lijstr.platform.jooq.Tables.JOB_RUN
import org.jooq.DSLContext
import org.jooq.JSONB
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Records each job run (start, end, counts, error) in `job_run` for the admin job list. */
@Component
class JobRuns(
    private val dsl: DSLContext,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val json = jacksonObjectMapper()

    /** Runs [job]; its returned counts become the summary. Failures are recorded, logged and swallowed. */
    fun record(
        name: String,
        job: () -> Map<String, Any>,
    ): Map<String, Any>? = complete(begin(name), name, job)

    /** The `running` row for a run about to start; [complete] finishes it. */
    fun begin(name: String): Long =
        dsl
            .insertInto(JOB_RUN)
            .set(JOB_RUN.JOB, name)
            .set(JOB_RUN.STATUS, "running")
            .returning(JOB_RUN.ID)
            .fetchSingle()
            .id!!

    fun complete(
        id: Long,
        name: String,
        job: () -> Map<String, Any>,
    ): Map<String, Any>? {
        // A failing job must never take the scheduler down; the error is kept for the admin list.
        return runCatching(job)
            .onSuccess { summary ->
                finish(id, "succeeded", summary, null)
                log.info("Job {} done: {}", name, summary)
            }.onFailure { e ->
                if (e is Error) throw e
                finish(id, "failed", null, e.message ?: e.javaClass.simpleName)
                log.error("Job {} failed", name, e)
            }.getOrNull()
    }

    private fun finish(
        id: Long,
        status: String,
        summary: Map<String, Any>?,
        error: String?,
    ) {
        dsl
            .update(JOB_RUN)
            .set(JOB_RUN.STATUS, status)
            .set(JOB_RUN.FINISHED_AT, OffsetDateTime.now(ZoneOffset.UTC))
            .set(JOB_RUN.SUMMARY, summary?.let { JSONB.valueOf(json.writeValueAsString(it)) })
            .set(JOB_RUN.ERROR, error)
            .where(JOB_RUN.ID.eq(id))
            .execute()
    }
}
