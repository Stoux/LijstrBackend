package nl.lijstr.social.digest

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserSettings
import nl.lijstr.platform.jobs.JobRuns
import nl.lijstr.platform.jooq.Tables.DIGEST_RUN
import nl.lijstr.platform.mail.Mailer
import nl.lijstr.platform.mail.OutgoingMail
import nl.lijstr.social.calculation.DigestInterval
import nl.lijstr.social.calculation.DigestSchedule
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

data class DigestPreview(
    val subject: String,
    val html: String,
    val text: String,
)

/** Sends the digests that are due today; each person's period runs from their last one. */
@Service
class Digests(
    private val db: DSLContext,
    private val settings: UserSettings,
    private val builder: DigestBuilder,
    private val mailer: Mailer,
    private val clock: Clock,
) {
    fun run(today: LocalDate = LocalDate.now(clock.withZone(AMSTERDAM))): Map<String, Any> {
        val last =
            db
                .select(DIGEST_RUN.USER_ID, DSL.max(DIGEST_RUN.SENT_AT))
                .from(DIGEST_RUN)
                .groupBy(DIGEST_RUN.USER_ID)
                .fetchMap(DIGEST_RUN.USER_ID, DSL.max(DIGEST_RUN.SENT_AT))
        val due =
            settings.digestReaders().filter {
                val lastSent = last[it.userId]?.atZoneSameInstant(AMSTERDAM)?.toLocalDate()
                DigestSchedule.isDue(DigestInterval.of(it.digestInterval), it.digestDay, lastSent, today)
            }
        val sent =
            due.count { reader ->
                val now = OffsetDateTime.now(clock)
                val since = last[reader.userId] ?: now.minusDays(DigestInterval.of(reader.digestInterval).days)
                val mail = builder.build(reader, since)
                val target = settings.mailTarget(reader.userId)
                if (mail.empty || target == null) return@count false
                mailer.send(OutgoingMail(target.email, mail.subject, mail.html, mail.text, TAG))
                db
                    .insertInto(DIGEST_RUN)
                    .set(DIGEST_RUN.USER_ID, reader.userId)
                    .set(DIGEST_RUN.SENT_AT, now)
                    .set(DIGEST_RUN.PERIOD_FROM, since)
                    .set(DIGEST_RUN.PERIOD_TO, now)
                    .execute()
                true
            }
        return mapOf("due" to due.size, "sent" to sent)
    }

    /** What the next digest would say right now (Settings). */
    fun preview(userId: Long): DigestPreview {
        val reader = settings.social(userId)
        val now = OffsetDateTime.now(clock)
        val since =
            db
                .select(DSL.max(DIGEST_RUN.SENT_AT))
                .from(DIGEST_RUN)
                .where(DIGEST_RUN.USER_ID.eq(userId))
                .fetchOne(0, OffsetDateTime::class.java)
                ?: now.minusDays(DigestInterval.of(reader.digestInterval).days)
        val mail = builder.build(reader, since)
        return DigestPreview(mail.subject, mail.html, mail.text)
    }

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
        const val TAG = "digest"
    }
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("lijstr.jobs.enabled")
class DigestJobSchedule(
    private val runs: JobRuns,
    private val digests: Digests,
) {
    @Scheduled(cron = "\${lijstr.jobs.cron.digest}", zone = "Europe/Amsterdam")
    fun send() {
        runs.record("digest") { digests.run() }
    }
}

@RestController
@Tag(name = "me")
class DigestController(
    private val digests: Digests,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/me/digest/preview")
    @Operation(operationId = "digestPreview", summary = "Your next digest as it would go out now")
    fun preview(): DigestPreview = digests.preview(currentUsers.require().id)
}
