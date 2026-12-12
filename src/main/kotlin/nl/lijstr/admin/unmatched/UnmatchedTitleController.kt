package nl.lijstr.admin.unmatched

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Positive
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.audit.AuditUndo
import nl.lijstr.platform.audit.Audited
import nl.lijstr.platform.jooq.tables.records.UnmatchedTitleRecord
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

data class UnmatchedTitle(
    val id: Long,
    val oldMovieId: Long,
    val imdbId: String?,
    val oldTitle: String,
    val year: Int?,
    val candidates: List<UnmatchedTitles.Candidate>,
    /** Rows waiting for the pick: answers, scores and reviews, watches, comments, list entries. */
    val waiting: Int,
    val skipped: Boolean,
    /** "Geen film, weggooien": its opinions were dropped. */
    val discarded: Boolean,
    val resolvedTitle: TitleSummary?,
    val resolvedAt: OffsetDateTime?,
)

data class ResolveRequest(
    @field:Positive val tmdbId: Long,
)

data class ResolveResult(
    val unmatched: UnmatchedTitle,
    /** Null when the title was already picked. */
    val attached: Attached?,
)

data class SkipRequest(
    val skipped: Boolean = true,
)

private const val DISCARD = "unmatched.discard"

/** Terugdraaien for "weggooien": back on the queue with what was waiting. */
@Component
class DiscardUndo(
    private val unmatched: UnmatchedTitles,
) : AuditUndo {
    override val action = DISCARD

    override fun undo(
        entry: Audited,
        actorId: Long,
    ) = unmatched.restore(entry.target.id!!, entry.before?.get("pending") as String?)
}

/** The import fix list ("Niet gematcht"): the admin picks the TMDB title, opinions attach at once. */
@RestController
@Tag(name = "admin")
class UnmatchedTitleController(
    private val currentUsers: CurrentUsers,
    private val unmatched: UnmatchedTitles,
    private val titles: CatalogTitles,
    private val audit: AuditLog,
) {
    @GetMapping("/admin/unmatched-titles")
    @Operation(operationId = "adminListUnmatchedTitles", summary = "All of them, or with open=true the queue")
    fun list(
        @RequestParam(defaultValue = "false") open: Boolean,
    ): List<UnmatchedTitle> {
        currentUsers.requirePermission(Permission.ADMIN)
        return views(if (open) unmatched.open() else unmatched.list())
    }

    @PostMapping("/admin/unmatched-titles/{id}/resolve")
    @Operation(operationId = "adminResolveUnmatchedTitle")
    fun resolve(
        @PathVariable id: Long,
        @Valid @RequestBody body: ResolveRequest,
    ): ResolveResult {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val (row, attached) = unmatched.resolve(id, body.tmdbId, admin.id)
        if (attached != null) {
            audit.record(
                admin.id,
                "unmatched.resolve",
                AuditTarget("title", row.resolvedTitleId),
                after =
                    mapOf("oldTitle" to row.oldTitle, "unmatchedId" to id),
            )
        }
        return ResolveResult(views(listOf(row)).single(), attached)
    }

    @PostMapping("/admin/unmatched-titles/{id}/discard")
    @Transactional
    @Operation(
        operationId = "adminDiscardUnmatchedTitle",
        summary = "Geen film, weggooien: its waiting opinions are dropped",
    )
    fun discard(
        @PathVariable id: Long,
    ): UnmatchedTitle {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val (row, pending) = unmatched.discard(id)
        audit.record(
            admin.id,
            DISCARD,
            AuditTarget("unmatched", id),
            before = mapOf("oldTitle" to row.oldTitle, "pending" to pending?.data()),
        )
        return views(listOf(row)).single()
    }

    @PostMapping("/admin/unmatched-titles/{id}/skip")
    @Operation(operationId = "adminSkipUnmatchedTitle")
    fun skip(
        @PathVariable id: Long,
        @RequestBody body: SkipRequest,
    ): UnmatchedTitle {
        currentUsers.requirePermission(Permission.ADMIN)
        return views(listOf(unmatched.skip(id, body.skipped))).single()
    }

    private fun views(rows: List<UnmatchedTitleRecord>): List<UnmatchedTitle> {
        val resolved = titles.summaries(rows.mapNotNull { it.resolvedTitleId }, Lang.NL)
        return rows.map { r ->
            val pending = unmatched.pending(r)
            UnmatchedTitle(
                id = r.id!!,
                oldMovieId = r.oldMovieId!!,
                imdbId = r.imdbId,
                oldTitle = r.oldTitle!!,
                year = r.year?.toInt(),
                candidates = unmatched.candidates(r),
                waiting =
                    pending.states.size + pending.ratings.size + pending.watches.size + pending.comments.size +
                        pending.listIds.size,
                skipped = r.skipped == true,
                discarded = r.discarded == true,
                resolvedTitle = r.resolvedTitleId?.let { resolved[it] },
                resolvedAt = r.resolvedAt,
            )
        }
    }
}
