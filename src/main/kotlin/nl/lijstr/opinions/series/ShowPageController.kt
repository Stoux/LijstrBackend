package nl.lijstr.opinions.series

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.langFor
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

data class FeedUrl(
    val url: String?,
)

@RestController
@Tag(name = "series")
class ShowPageController(
    private val pages: ShowPages,
    private val episodes: EpisodePages,
    private val schedule: SeriesSchedule,
    private val feeds: CalendarFeeds,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val throttle: FeedThrottle,
) {
    @GetMapping("/shows/{id}")
    @Operation(operationId = "getShow", summary = "Show page; people come from ?group or your first group listing it")
    fun show(
        @PathVariable id: Long,
        @RequestParam(required = false) group: String?,
    ): ShowDetail = pages.show(currentUsers.current()?.id, id, group)

    @GetMapping("/shows/{id}/seasons/{n}")
    @Operation(operationId = "getSeason")
    fun season(
        @PathVariable id: Long,
        @PathVariable n: Int,
        @RequestParam(required = false) group: String?,
    ): SeasonPage = episodes.season(currentUsers.current()?.id, id, n, group)

    @GetMapping("/episodes/{id}")
    @Operation(operationId = "getEpisode")
    fun episode(
        @PathVariable id: Long,
        @RequestParam(required = false) group: String?,
    ): EpisodePage = episodes.episode(currentUsers.current()?.id, id, group)

    @GetMapping("/me/up-next")
    @Operation(operationId = "getUpNext", summary = "First unseen aired episode of every show you watch, rewatches too")
    fun upNext(): List<UpNextItem> {
        val viewer = currentUsers.require().id
        return schedule.upNext(viewer, users.langFor(viewer))
    }

    @GetMapping("/me/calendar")
    @Operation(operationId = "getCalendar", summary = "Episodes and premieres in [from, to], by layer")
    fun calendar(
        @RequestParam(required = false) from: LocalDate?,
        @RequestParam(required = false) to: LocalDate?,
        @Parameter(
            description = "Comma separated: watching, wish, returning, reviewers",
        ) @RequestParam(required = false) layers: String?,
        @RequestParam(required = false, defaultValue = "false") specials: Boolean,
    ): Calendar {
        val viewer = currentUsers.require().id
        val start = from ?: LocalDate.now().minusDays(DEFAULT_BACK)
        val end = to ?: start.plusDays(DEFAULT_SPAN)
        if (end.isBefore(start) ||
            start.plusDays(MAX_SPAN).isBefore(end)
        ) {
            throw ApiException(ErrorCode.BAD_REQUEST, "At most a year", "bad_range")
        }
        val picked = layers?.split(",")?.mapNotNull { Layer.of(it.trim()) }?.toSet() ?: Layer.entries.toSet()
        return schedule.calendar(viewer, start, end, picked, specials, users.langFor(viewer))
    }

    @GetMapping("/me/ical")
    @Operation(operationId = "getCalendarFeed", summary = "Your iCal feed URL, if you made one")
    fun feed(): FeedUrl = FeedUrl(feeds.url(currentUsers.require().id))

    @PostMapping("/me/ical")
    @Operation(operationId = "rotateCalendarFeed", summary = "A new secret feed URL; the old one stops working")
    fun rotate(): FeedUrl = FeedUrl(feeds.rotate(currentUsers.require().id))

    @DeleteMapping("/me/ical")
    @Operation(operationId = "revokeCalendarFeed")
    fun revoke(): ResponseEntity<Unit> {
        feeds.revoke(currentUsers.require().id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/ical/{token}.ics", produces = ["text/calendar"])
    @Operation(operationId = "calendarFeed", summary = "The iCal feed itself (secret URL, no session)")
    fun ics(
        @PathVariable token: String,
        request: HttpServletRequest,
    ): ResponseEntity<String> {
        throttle.check(token, request.remoteAddr)
        val body = feeds.ics(token) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/calendar;charset=UTF-8")).body(body)
    }

    private companion object {
        const val DEFAULT_BACK = 7L
        const val DEFAULT_SPAN = 52L
        const val MAX_SPAN = 366L
    }
}
