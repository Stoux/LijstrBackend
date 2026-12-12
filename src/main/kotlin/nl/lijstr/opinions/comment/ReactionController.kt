package nl.lijstr.opinions.comment

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.opinions.calculation.Reaction
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RestController

/** Reactions on reviews and comments, and the admin's hide. */
@RestController
@Tag(name = "titles")
class ReactionController(
    private val feedback: Feedback,
    private val comments: Comments,
    private val currentUsers: CurrentUsers,
) {
    @PutMapping("/ratings/{id}/reactions/{emoji}")
    @Operation(operationId = "reactOnRating", summary = "Your emoji on someone's review; answers its reactions")
    fun reactOnRating(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): List<Reaction> = feedback.react(currentUsers.require().id, FeedbackTarget.RATING, id, emoji, on = true)

    @DeleteMapping("/ratings/{id}/reactions/{emoji}")
    @Operation(operationId = "unreactOnRating")
    fun unreactOnRating(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): List<Reaction> = feedback.react(currentUsers.require().id, FeedbackTarget.RATING, id, emoji, on = false)

    @PutMapping("/comments/{id}/reactions/{emoji}")
    @Operation(operationId = "reactOnComment", summary = "Your emoji on a comment; answers its reactions")
    fun reactOnComment(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): List<Reaction> = feedback.react(currentUsers.require().id, FeedbackTarget.COMMENT, id, emoji, on = true)

    @DeleteMapping("/comments/{id}/reactions/{emoji}")
    @Operation(operationId = "unreactOnComment")
    fun unreactOnComment(
        @PathVariable id: Long,
        @PathVariable emoji: String,
    ): List<Reaction> = feedback.react(currentUsers.require().id, FeedbackTarget.COMMENT, id, emoji, on = false)

    @PostMapping("/admin/comments/{id}/hide")
    @Operation(operationId = "hideComment", summary = "Admin: hide a comment for everyone else")
    fun hide(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        comments.hide(currentUsers.requirePermission(Permission.ADMIN).id, id, hidden = true)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/admin/comments/{id}/hide")
    @Operation(operationId = "unhideComment")
    fun unhide(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        comments.hide(currentUsers.requirePermission(Permission.ADMIN).id, id, hidden = false)
        return ResponseEntity.noContent().build()
    }
}
