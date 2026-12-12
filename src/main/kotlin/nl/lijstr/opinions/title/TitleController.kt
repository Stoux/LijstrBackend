package nl.lijstr.opinions.title

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.opinions.comment.Comment
import nl.lijstr.opinions.comment.Comments
import nl.lijstr.opinions.comment.NewComment
import nl.lijstr.opinions.comment.Thread
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class CommentRequest(
    @field:NotBlank @field:Size(max = BODY_MAX) val bodyMd: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val spoiler: Boolean = false,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @field:Pattern(regexp = "public|members")
    val visibility: String = "public",
    @field:Schema(description = "Whose entry this replies to; absent = the discussion") val onUser: Long? = null,
    @field:Schema(
        description = "With onUser: replies on their review of this season of the show",
    ) val season: Int? = null,
    @field:Schema(description = "An episode of this show; absent = the discussion") val episodeId: Long? = null,
    @field:Schema(
        description = "Discussion and episodes: the top-level comment this answers",
    ) val parentId: Long? = null,
)

data class CommentEdit(
    @field:NotBlank @field:Size(max = BODY_MAX) val bodyMd: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val spoiler: Boolean = false,
)

private const val BODY_MAX = 20_000

@RestController
@Tag(name = "titles")
class TitleController(
    private val details: TitleDetails,
    private val timeline: TitleTimeline,
    private val comments: Comments,
    private val visibility: VisibilityService,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/titles/{id}")
    @Operation(
        operationId = "getTitle",
        summary = "The title page; people come from ?group or your first group listing it",
    )
    fun get(
        @PathVariable id: Long,
        @RequestParam(required = false) group: String?,
    ): TitleDetail = details.of(currentUsers.current()?.id, id, group)

    @GetMapping("/titles/{id}/timeline")
    @Operation(operationId = "getTitleTimeline")
    fun timeline(
        @PathVariable id: Long,
        @RequestParam group: String,
    ): List<TimelineEvent> {
        val viewer = currentUsers.current()?.id
        return timeline.of(
            viewer,
            visibility.visibleGroup(viewer, group) ?: throw ApiException(ErrorCode.NOT_FOUND),
            id,
        )
    }

    @GetMapping("/titles/{id}/comments")
    @Operation(
        operationId = "getComments",
        summary = "A person's thread (on), an episode's (episode) or the discussion",
    )
    fun comments(
        @PathVariable id: Long,
        @RequestParam group: String,
        @Parameter(description = "User id whose entry the thread hangs on") @RequestParam(required = false) on: Long?,
        @Parameter(description = "With on: their season review's thread") @RequestParam(required = false) season: Int?,
        @Parameter(description = "Episode id") @RequestParam(required = false) episode: Long?,
    ): List<Comment> {
        val user = currentUsers.current()
        val viewed = visibility.visibleGroup(user?.id, group) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return comments.thread(
            user?.id,
            viewed,
            id,
            threadOf(on, season, episode),
            admin =
                user?.has(Permission.ADMIN) == true,
        )
    }

    @PostMapping("/titles/{id}/comments")
    @Operation(operationId = "postComment")
    fun post(
        @PathVariable id: Long,
        @Valid @RequestBody body: CommentRequest,
    ): ResponseEntity<Comment> {
        val thread = threadOf(body.onUser, body.season, body.episodeId)
        val comment =
            comments.post(
                currentUsers.require().id,
                id,
                NewComment(body.bodyMd, body.spoiler, body.visibility, thread, body.parentId),
            )
        return ResponseEntity.status(CREATED).body(comment)
    }

    @PatchMapping("/comments/{id}")
    @Operation(operationId = "editComment")
    fun edit(
        @PathVariable id: Long,
        @Valid @RequestBody body: CommentEdit,
    ): Comment = comments.edit(currentUsers.require().id, id, body.bodyMd, body.spoiler)

    @DeleteMapping("/comments/{id}")
    @Operation(operationId = "deleteComment")
    fun delete(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        comments.delete(currentUsers.require().id, id)
        return ResponseEntity.noContent().build()
    }

    private fun threadOf(
        onUser: Long?,
        season: Int?,
        episode: Long?,
    ): Thread =
        when {
            onUser != null -> Thread.Person(onUser, season)
            episode != null -> Thread.Episode(episode)
            else -> Thread.Discussion
        }

    private companion object {
        const val CREATED = 201
    }
}
