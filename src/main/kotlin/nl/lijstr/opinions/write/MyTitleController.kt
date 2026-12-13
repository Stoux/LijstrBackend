package nl.lijstr.opinions.write

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ApiFieldError
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.watching.NewWatch
import nl.lijstr.watching.WatchPrecision
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

data class StateRequest(
    val a: Answer? = null,
    val w: Boolean? = null,
    val noScoreOk: Boolean? = null,
)

data class RatingRequest(
    @field:Schema(description = "1.0-10.0, one decimal") val s: Double? = null,
    @field:Size(max = REVIEW_MAX) val review: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val spoiler: Boolean = false,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @field:Pattern(regexp = "public|members")
    val visibility: String = "public",
)

data class WatchRequest(
    @field:Schema(description = "When; null with precision none = undated") val at: OffsetDateTime? = null,
    val precision: WatchPrecision,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val partial: Boolean = false,
    @field:Size(max = WHERE_MAX) val whereKind: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val with: List<Long> = emptyList(),
)

data class LogRequest(
    val mode: LogMode,
    @field:Valid val rating: RatingRequest? = null,
    @field:Valid val watch: WatchRequest? = null,
)

private const val REVIEW_MAX = 20_000
private const val WHERE_MAX = 40

/** Your own answers, ratings and watches. Every write answers with your new state and an undo token. */
@RestController
@Tag(name = "my-titles")
class MyTitleController(
    private val myTitles: MyTitles,
    private val currentUsers: CurrentUsers,
    private val groups: UserGroupsLookup,
    private val catalog: Catalog,
) {
    @GetMapping("/titles/{id}/me")
    @Operation(operationId = "getMyTitle")
    fun me(
        @PathVariable id: Long,
    ): MyTitle = myTitles.view(currentUsers.require().id, id)

    @PutMapping("/titles/{id}/state")
    @Operation(operationId = "setTitleState", summary = "Answer (seen / not / unsure / none), Wil zien, Laat maar")
    fun state(
        @PathVariable id: Long,
        @RequestBody body: StateRequest,
    ): MyTitle = myTitles.changeState(writer(id), id, StateChange(body.a, body.w, body.noScoreOk))

    @PostMapping("/titles/{id}/log")
    @Operation(
        operationId = "logTitle",
        summary = "Score / review and/or a watch",
        description = "edit = fix the current rating, new = new version, unchanged = watch only",
    )
    fun log(
        @PathVariable id: Long,
        @Valid @RequestBody body: LogRequest,
    ): MyTitle {
        val user = writer(id)
        val rating = body.rating?.let { RatingInput(it.s, it.review, it.spoiler, it.visibility) }
        return myTitles.log(user, id, LogEntry(body.mode, rating, body.watch?.toNew(user, "watch.")))
    }

    @PatchMapping("/watches/{id}")
    @Operation(operationId = "updateWatch")
    fun updateWatch(
        @PathVariable id: Long,
        @Valid @RequestBody body: WatchRequest,
    ): MyTitle {
        val user = currentUsers.require().id
        return myTitles.changeWatch(user, id, body.toNew(user))
    }

    @DeleteMapping("/watches/{id}")
    @Operation(operationId = "deleteWatch")
    fun deleteWatch(
        @PathVariable id: Long,
    ): MyTitle = myTitles.changeWatch(currentUsers.require().id, id, null)

    @PostMapping("/undo/{token}")
    @Operation(operationId = "undo", summary = "Take back a write; restores answer, ratings and watches as they were")
    fun undo(
        @PathVariable token: String,
    ): MyTitle = myTitles.undo(currentUsers.require().id, token)

    /** Answering or logging a show needs the shows permission, like the series endpoints. */
    private fun writer(titleId: Long): Long {
        val user = currentUsers.require()
        val show = catalog.listMeta(listOf(titleId), Lang.EN).titles[titleId]?.kind == TitleKind.SHOW
        return if (show) currentUsers.requirePermission(Permission.SHOWS).id else user.id
    }

    // "With whom" only names people you share a group with. A dated precision needs its date.
    private fun WatchRequest.toNew(
        userId: Long,
        path: String = "",
    ): NewWatch {
        if (precision != WatchPrecision.NONE && at == null) {
            val error = ApiFieldError("${path}at", "required", "A ${precision.code} watch needs at")
            throw ApiException(ErrorCode.VALIDATION_FAILED, "Invalid request", fieldErrors = listOf(error))
        }
        val allowed = groups.coMemberIds(userId)
        if (!allowed.containsAll(
                with,
            )
        ) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Unknown people in with", "unknown_with")
        }
        return NewWatch(at, precision, partial, whereKind, with)
    }
}
