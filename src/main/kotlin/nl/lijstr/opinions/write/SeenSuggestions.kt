package nl.lijstr.opinions.write

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.watching.NewWatch
import nl.lijstr.watching.Watches
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** "Met jou gezien": Klopt logs the watch (their date, no score), Nee closes it. */
@RestController
@Tag(name = "me")
class SeenSuggestions(
    private val watches: Watches,
    private val myTitles: MyTitles,
    private val currentUsers: CurrentUsers,
) {
    @PostMapping("/me/seen-suggestions/{id}/confirm")
    @Operation(
        operationId = "confirmSeenSuggestion",
        summary = "Klopt: logs it as seen, dated like theirs, without a score",
    )
    fun confirm(
        @PathVariable id: Long,
    ): MyTitle {
        val userId = currentUsers.require().id
        val suggestion = watches.withSuggestion(userId, id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val title =
            myTitles.log(
                userId,
                suggestion.titleId,
                LogEntry(LogMode.UNCHANGED, null, NewWatch(suggestion.at, suggestion.precision)),
            )
        watches.resolveSuggestion(id, confirmed = true)
        return title
    }

    @PostMapping("/me/seen-suggestions/{id}/dismiss")
    @Operation(operationId = "dismissSeenSuggestion")
    fun dismiss(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        val userId = currentUsers.require().id
        watches.withSuggestion(userId, id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        watches.resolveSuggestion(id, confirmed = false)
        return ResponseEntity.noContent().build()
    }
}
