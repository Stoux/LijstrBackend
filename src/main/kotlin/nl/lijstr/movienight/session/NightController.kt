package nl.lijstr.movienight.session

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.movienight.calculation.Answers
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.time.OffsetDateTime

data class CreateNight(
    val groupId: Long? = null,
)

data class GuestRequest(
    @field:NotBlank @field:Size(max = NAME_MAX) val name: String,
)

data class PickRequest(
    val titleId: Long,
)

data class VoteRequest(
    val yes: Boolean,
)

data class LogNight(
    val at: OffsetDateTime? = null,
    @field:Size(max = NAME_MAX) val where: String? = null,
)

private const val NAME_MAX = 30
private const val GUEST = "X-Guest-Token"

/**
 * Filmavond (lijstr-rework.md §5b). Routes under `/movie-nights/{code}` are public for guests;
 * [Participants] lets in members and guests with a token, everyone else gets a 404.
 */
@RestController
@Tag(name = "movie-night")
class NightController(
    private val nights: NightService,
    private val play: NightPlay,
    private val log: NightLog,
) {
    @PostMapping("/movie-nights")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createMovieNight", summary = "Host a new night; the group feeds the deck")
    fun create(
        @RequestBody(required = false) body: CreateNight?,
    ): Night = nights.create(body?.groupId)

    @GetMapping("/movie-nights/{code}")
    @Operation(operationId = "movieNight", summary = "The night as you see it (also the polling fallback)")
    fun night(
        @PathVariable code: String,
        @RequestHeader(GUEST, required = false) guest: String?,
    ): Night = nights.view(code, guest)

    @PostMapping("/movie-nights/{code}/join")
    @Operation(operationId = "joinMovieNight", summary = "Join with your account")
    fun join(
        @PathVariable code: String,
    ): Night = nights.join(code)

    @PostMapping("/movie-nights/{code}/guests")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "joinMovieNightAsGuest", summary = "Join by name, no account; returns your guest token")
    fun guest(
        @PathVariable code: String,
        @Valid @RequestBody body: GuestRequest,
    ): GuestJoin = nights.guest(code, body.name)

    @PostMapping("/movie-nights/{code}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "leaveMovieNight", summary = "Leave the night")
    fun leave(
        @PathVariable code: String,
        @RequestHeader(GUEST, required = false) guest: String?,
    ) = nights.leave(code, guest)

    @PutMapping("/movie-nights/{code}/answers")
    @Operation(operationId = "answerMovieNight", summary = "Your answers to the quick questions")
    fun answers(
        @PathVariable code: String,
        @RequestHeader(GUEST, required = false) guest: String?,
        @RequestBody body: Answers,
    ): Night = nights.answer(code, guest, body)

    @GetMapping("/movie-nights/{code}/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    @Operation(operationId = "movieNightStream", summary = "SSE: a `night` event on every change; guests pass ?guest=")
    fun stream(
        @PathVariable code: String,
        @RequestHeader(GUEST, required = false) header: String?,
        @RequestParam(required = false) guest: String?,
    ): SseEmitter = nights.stream(code, header ?: guest)

    @PostMapping("/movie-nights/{code}/questions")
    @Operation(operationId = "movieNightQuestions", summary = "Host: on to the questions")
    fun questions(
        @PathVariable code: String,
    ): Night = play.questions(code)

    @PostMapping("/movie-nights/{code}/start")
    @Operation(operationId = "startMovieNight", summary = "Host: start swiping with the answers so far")
    fun start(
        @PathVariable code: String,
    ): Night = play.start(code)

    @PostMapping("/movie-nights/{code}/pick")
    @Operation(operationId = "pickMovieNight", summary = "Host: pick a title, which ends the night")
    fun pick(
        @PathVariable code: String,
        @RequestBody body: PickRequest,
    ): Night = play.pick(code, body.titleId)

    @PostMapping("/movie-nights/{code}/end")
    @Operation(operationId = "endMovieNight", summary = "Host: end without a pick")
    fun end(
        @PathVariable code: String,
    ): Night = play.end(code)

    @GetMapping("/movie-nights/{code}/deck")
    @Operation(operationId = "movieNightDeck", summary = "Deck cards from a position; the same order for everyone")
    fun deck(
        @PathVariable code: String,
        @RequestHeader(GUEST, required = false) guest: String?,
        @RequestParam(defaultValue = "0") from: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): DeckPage = play.deck(code, guest, from.coerceAtLeast(0), size.coerceIn(1, PAGE_MAX))

    @PutMapping("/movie-nights/{code}/votes/{titleId}")
    @Operation(operationId = "voteMovieNight", summary = "Swipe: yes or no; others' votes stay hidden until the end")
    fun vote(
        @PathVariable code: String,
        @PathVariable titleId: Long,
        @RequestHeader(GUEST, required = false) guest: String?,
        @RequestBody body: VoteRequest,
    ): VoteResult = play.vote(code, guest, titleId, body.yes)

    @PostMapping("/movie-nights/{code}/log")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
        operationId = "logMovieNight",
        summary = "Samen gezien: log the pick for you with the others as Gezien met",
    )
    fun log(
        @PathVariable code: String,
        @Valid @RequestBody(required = false) body: LogNight?,
    ) = log.log(code, body?.at, body?.where)

    private companion object {
        const val PAGE_MAX = 50
    }
}
