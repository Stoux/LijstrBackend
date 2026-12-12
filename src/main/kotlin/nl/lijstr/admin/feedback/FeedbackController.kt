package nl.lijstr.admin.feedback

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.constraints.Pattern
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.FEEDBACK
import org.jooq.DSLContext
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.Clock
import java.time.OffsetDateTime

data class FeedbackCreated(
    val id: Long,
)

data class FeedbackItem(
    val id: Long,
    val user: UserRef?,
    val text: String,
    val pageUrl: String?,
    val hasScreenshot: Boolean,
    val status: String,
    val at: OffsetDateTime,
)

data class FeedbackStatus(
    @field:Pattern(regexp = "new|seen|done") val status: String,
)

/** The in-app "Feedback" form (m9-polish.md) and the admin inbox it lands in. */
@RestController
@Tag(name = "admin")
class FeedbackController(
    private val currentUsers: CurrentUsers,
    private val db: DSLContext,
    private val users: UserDirectory,
    private val clock: Clock,
) {
    @PostMapping("/feedback", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
        operationId = "sendFeedback",
        summary = "Feedback with the page it was sent from and an optional screenshot",
    )
    fun send(
        @RequestParam text: String,
        @RequestParam(required = false) pageUrl: String?,
        @RequestPart(required = false) screenshot: MultipartFile?,
    ): FeedbackCreated {
        val user = currentUsers.require()
        val body = text.trim()
        if (body.isEmpty() || body.length > TEXT_MAX || (pageUrl?.length ?: 0) > URL_MAX) {
            throw ApiException(ErrorCode.VALIDATION_FAILED)
        }
        val image = screenshot?.takeIf { !it.isEmpty }
        if (image != null && (image.contentType !in IMAGE_TYPES || image.size > IMAGE_MAX)) {
            throw ApiException(ErrorCode.UNSUPPORTED_MEDIA_TYPE)
        }
        val id =
            db
                .insertInto(FEEDBACK)
                .set(FEEDBACK.USER_ID, user.id)
                .set(FEEDBACK.TEXT, body)
                .set(FEEDBACK.PAGE_URL, pageUrl)
                .set(FEEDBACK.SCREENSHOT, image?.bytes)
                .set(FEEDBACK.SCREENSHOT_TYPE, image?.contentType)
                .set(FEEDBACK.CREATED_AT, OffsetDateTime.now(clock))
                .returning(FEEDBACK.ID)
                .fetchSingle()
                .id!!
        return FeedbackCreated(id)
    }

    @GetMapping("/admin/feedback")
    @Operation(operationId = "adminFeedback", summary = "The feedback inbox, newest first")
    fun list(
        @RequestParam(required = false) status: String?,
    ): List<FeedbackItem> {
        currentUsers.requirePermission(Permission.ADMIN)
        val rows =
            db
                .select(
                    FEEDBACK.ID,
                    FEEDBACK.USER_ID,
                    FEEDBACK.TEXT,
                    FEEDBACK.PAGE_URL,
                    FEEDBACK.SCREENSHOT_TYPE,
                    FEEDBACK.STATUS,
                    FEEDBACK.CREATED_AT,
                ).from(FEEDBACK)
                .where(listOfNotNull(status?.let { FEEDBACK.STATUS.eq(it) }))
                .orderBy(FEEDBACK.CREATED_AT.desc(), FEEDBACK.ID.desc())
                .fetch()
        val refs = users.refs(rows.map { it.value2()!! }.distinct()).associateBy { it.id }
        return rows.map {
            FeedbackItem(
                it.value1()!!,
                refs[it.value2()],
                it.value3()!!,
                it.value4(),
                it.value5() != null,
                it.value6()!!,
                it.value7()!!,
            )
        }
    }

    @GetMapping("/admin/feedback/{id}/screenshot")
    @Operation(operationId = "adminFeedbackScreenshot", summary = "The screenshot as sent")
    fun screenshot(
        @PathVariable id: Long,
    ): ResponseEntity<ByteArray> {
        currentUsers.requirePermission(Permission.ADMIN)
        val row =
            db
                .select(FEEDBACK.SCREENSHOT, FEEDBACK.SCREENSHOT_TYPE)
                .from(FEEDBACK)
                .where(FEEDBACK.ID.eq(id), FEEDBACK.SCREENSHOT.isNotNull)
                .fetchOne() ?: throw ApiException(ErrorCode.NOT_FOUND)
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(row.value2()!!)).body(row.value1())
    }

    @PatchMapping("/admin/feedback/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminFeedbackStatus", summary = "Mark as new, seen or done")
    fun status(
        @PathVariable id: Long,
        @jakarta.validation.Valid @RequestBody body: FeedbackStatus,
    ) {
        currentUsers.requirePermission(Permission.ADMIN)
        val updated =
            db
                .update(FEEDBACK)
                .set(FEEDBACK.STATUS, body.status)
                .where(FEEDBACK.ID.eq(id))
                .execute()
        if (updated == 0) throw ApiException(ErrorCode.NOT_FOUND)
    }

    private companion object {
        const val TEXT_MAX = 4_000
        const val URL_MAX = 2_000
        const val IMAGE_MAX = 3L * 1024 * 1024
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp")
    }
}
