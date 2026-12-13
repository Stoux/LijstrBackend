package nl.lijstr.opinions.comment

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Pattern
import nl.lijstr.identity.CurrentUser
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

data class VisibilityRequest(
    @field:Pattern(regexp = "public|members") val visibility: String,
)

/**
 * Public or members-only on one review or comment, after the fact: by its author, or by an admin
 * (audited). A review flips with all its earlier versions, so history never shows more.
 */
@Service
class ContentVisibility(
    private val db: DSLContext,
    private val audit: AuditLog,
    private val events: ApplicationEventPublisher,
) {
    fun rating(
        by: CurrentUser,
        id: Long,
        visibility: String,
    ) {
        val rating = db.selectFrom(RATING).where(RATING.ID.eq(id)).fetchOne() ?: throw ApiException(ErrorCode.NOT_FOUND)
        allowed(by, rating.userId)
        val versions =
            RATING.USER_ID
                .eq(rating.userId)
                .and(RATING.TITLE_ID.eq(rating.titleId))
                .and(if (rating.seasonId == null) RATING.SEASON_ID.isNull else RATING.SEASON_ID.eq(rating.seasonId))
        db
            .update(RATING)
            .set(RATING.VISIBILITY, visibility)
            .where(versions)
            .execute()
        changed(by, Item(AuditTarget("rating", id), rating.userId, rating.titleId, rating.visibility), visibility)
    }

    fun comment(
        by: CurrentUser,
        id: Long,
        visibility: String,
    ) {
        val comment =
            db.selectFrom(COMMENT).where(COMMENT.ID.eq(id), COMMENT.DELETED_AT.isNull).fetchOne()
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        allowed(by, comment.authorId)
        db
            .update(COMMENT)
            .set(COMMENT.VISIBILITY, visibility)
            .where(COMMENT.ID.eq(id))
            .execute()
        changed(by, Item(AuditTarget("comment", id), comment.authorId, comment.titleId, comment.visibility), visibility)
    }

    private fun allowed(
        by: CurrentUser,
        author: Long,
    ) {
        if (by.id != author && !by.has(Permission.ADMIN)) throw ApiException(ErrorCode.NOT_FOUND)
    }

    private fun changed(
        by: CurrentUser,
        item: Item,
        after: String,
    ) {
        if (item.visibility == after) return
        if (by.id != item.author) {
            audit.record(
                by.id,
                "${item.target.kind}.visibility",
                item.target,
                mapOf("visibility" to item.visibility),
                mapOf("visibility" to after),
            )
        }
        events.publishEvent(OpinionChanged(item.author, item.titleId))
    }

    private data class Item(
        val target: AuditTarget,
        val author: Long,
        val titleId: Long,
        val visibility: String,
    )
}

@RestController
@Tag(name = "titles")
class ContentVisibilityController(
    private val visibility: ContentVisibility,
    private val currentUsers: CurrentUsers,
) {
    @PutMapping("/ratings/{id}/visibility")
    @Operation(
        operationId = "setRatingVisibility",
        summary = "Public or members-only on a review: its author or an admin",
    )
    fun rating(
        @PathVariable id: Long,
        @Valid @RequestBody body: VisibilityRequest,
    ): ResponseEntity<Unit> {
        visibility.rating(currentUsers.require(), id, body.visibility)
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/comments/{id}/visibility")
    @Operation(
        operationId = "setCommentVisibility",
        summary = "Public or members-only on a comment: its author or an admin",
    )
    fun comment(
        @PathVariable id: Long,
        @Valid @RequestBody body: VisibilityRequest,
    ): ResponseEntity<Unit> {
        visibility.comment(currentUsers.require(), id, body.visibility)
        return ResponseEntity.noContent().build()
    }
}
