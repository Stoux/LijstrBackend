package nl.lijstr.opinions.series

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.write.LogMode
import nl.lijstr.opinions.write.RatingInput
import nl.lijstr.opinions.write.RatingRequest
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.watching.calculation.SeasonStateKind
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import java.time.OffsetDateTime

data class CheckinRequest(
    @field:Schema(description = "When; absent = now") val at: OffsetDateTime? = null,
    @field:Schema(description = "Count it in your running rewatch", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val run: Boolean = false,
)

data class EpisodeOpinionRequest(
    @field:Schema(description = "1.0-10.0; null clears") val s: Double? = null,
    @field:Schema(description = "1 or -1; null clears") val t: Int? = null,
)

data class SeasonStateRequest(
    val n: Int,
    @field:Schema(description = "all, upto, some, unsure or none") @field:Pattern(regexp = "all|upto|some|unsure|none")
    val state: String,
    val upto: Int? = null,
)

data class SeasonsRequest(
    val a: Answer? = null,
    @field:Valid val states: List<SeasonStateRequest>,
)

data class ShowLogRequest(
    @field:Schema(description = "Season number; absent = the whole series") val season: Int? = null,
    val mode: LogMode,
    @field:Valid val rating: RatingRequest? = null,
    @field:Schema(
        description = "Wil stoppen: also set your status to stopped",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED,
    )
    val stop: Boolean = false,
)

data class ShowSettingsRequest(
    @field:Schema(description = "watching, stopped, archived, finished or auto (derived); absent = leave")
    @field:Pattern(regexp = "watching|stopped|archived|finished|auto")
    val status: String? = null,
    @field:Schema(description = "on, off or auto (your default); absent = leave") @field:Pattern(regexp = "on|off|auto")
    val includeSpecials: String? = null,
)

@RestController
@Tag(name = "series")
class SeriesController(
    private val lists: SeriesLists,
    private val writes: SeriesWrites,
    private val visibility: VisibilityService,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
) {
    @GetMapping("/groups/{slug}/shows")
    @Operation(operationId = "getShowSnapshot", summary = "The whole Series list of a group; If-None-Match → 304")
    fun snapshot(
        @PathVariable slug: String,
        @RequestParam(required = false) lang: String?,
        request: WebRequest,
    ): ResponseEntity<ShowSnapshot> {
        val viewer = currentUsers.current()?.id
        val view = lists.snapshot(group(viewer, slug), users.langFor(viewer, lang))
        // Weak, so Tomcat still gzips it.
        val etag = "W/\"${view.etag}\""
        if (request.checkNotModified(etag)) return ResponseEntity.status(NOT_MODIFIED).eTag(etag).build()
        return ResponseEntity
            .ok()
            .eTag(etag)
            .cacheControl(CacheControl.noCache().cachePrivate())
            .body(view.snapshot())
    }

    @GetMapping("/groups/{slug}/shows/me")
    @Operation(operationId = "getShowOverlay", summary = "Your own rows, pins, Up next and Achterstand counts")
    fun overlay(
        @PathVariable slug: String,
    ): ShowOverlay {
        val viewer = currentUsers.require().id
        return lists.overlay(group(viewer, slug), viewer, users.langFor(viewer))
    }

    @PostMapping("/episodes/{id}/checkin")
    @Operation(operationId = "checkin", summary = "SxEy gezien; DELETE /watches/{watchId} takes it back")
    fun checkin(
        @PathVariable id: Long,
        @RequestBody(required = false) body: CheckinRequest?,
    ): CheckinResult = writes.checkin(writer(), id, body?.at, body?.run ?: false)

    @PutMapping("/episodes/{id}/opinion")
    @Operation(operationId = "setEpisodeOpinion", summary = "Number and/or thumb; overwrites, nulls clear")
    fun opinion(
        @PathVariable id: Long,
        @RequestBody body: EpisodeOpinionRequest,
    ): MyEpisode = writes.opinion(writer(), id, body.s, body.t)

    @PutMapping("/episodes/{id}/reactions/{emoji}")
    @Operation(operationId = "addEpisodeReaction")
    fun react(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): MyEpisode = writes.react(writer(), id, emoji, on = true)

    @DeleteMapping("/episodes/{id}/reactions/{emoji}")
    @Operation(operationId = "removeEpisodeReaction")
    fun unreact(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): MyEpisode = writes.react(writer(), id, emoji, on = false)

    @PutMapping("/shows/{id}/seasons")
    @Operation(
        operationId = "setSeasonStates",
        summary = "Hele serie in één keer: per season all / upto / some / unsure / none",
    )
    fun seasons(
        @PathVariable id: Long,
        @Valid @RequestBody body: SeasonsRequest,
    ): MyShow =
        writes.seasons(
            writer(),
            id,
            body.a,
            body.states.map {
                NewSeasonState(
                    it.n,
                    if (it.state ==
                        "none"
                    ) {
                        null
                    } else {
                        SeasonStateKind.of(it.state)
                    },
                    it.upto,
                )
            },
        )

    @PostMapping("/shows/{id}/log")
    @Operation(operationId = "logShow", summary = "Series or season score + review; stop = wil stoppen")
    fun log(
        @PathVariable id: Long,
        @Valid @RequestBody body: ShowLogRequest,
    ): MyShow {
        val rating = body.rating?.let { RatingInput(it.s, it.review, it.spoiler, it.visibility) }
        return writes.log(writer(), id, body.season, body.mode, rating, body.stop)
    }

    @PutMapping("/shows/{id}/settings")
    @Operation(operationId = "setShowSettings", summary = "Your status and the specials toggle for this show")
    fun settings(
        @PathVariable id: Long,
        @Valid @RequestBody body: ShowSettingsRequest,
    ): MyShow = writes.settings(writer(), id, body.status, body.includeSpecials)

    @PostMapping("/shows/{id}/rewatch")
    @Operation(operationId = "startRewatch", summary = "Opnieuw kijken: a run with its own progress; 409 when one runs")
    fun startRewatch(
        @PathVariable id: Long,
    ): MyShow = writes.startRun(writer(), id)

    @DeleteMapping("/shows/{id}/rewatch")
    @Operation(operationId = "stopRewatch", summary = "Ends the run; the first run's progress stays")
    fun stopRewatch(
        @PathVariable id: Long,
    ): MyShow = writes.stopRun(writer(), id)

    @PostMapping("/shows/undo/{token}")
    @Operation(operationId = "undoShow", summary = "Takes back a season-state or log write")
    fun undo(
        @PathVariable token: String,
    ): MyShow = writes.undo(writer(), token)

    private fun group(
        viewer: Long?,
        slug: String,
    ): ViewedGroup =
        visibility.visibleGroup(viewer, slug)?.takeIf { it.showsEnabled } ?: throw ApiException(ErrorCode.NOT_FOUND)

    /** Writing about shows needs the shows permission; reading doesn't. */
    private fun writer(): Long = currentUsers.requirePermission(Permission.SHOWS).id

    private companion object {
        const val NOT_MODIFIED = 304
    }
}
