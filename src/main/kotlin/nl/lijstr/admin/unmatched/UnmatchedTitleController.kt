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
import nl.lijstr.platform.jooq.tables.records.UnmatchedTitleRecord
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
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

/** The import fix list ("Niet gematcht"): the admin picks the TMDB title, opinions attach at once. */
@RestController
@Tag(name = "admin")
class UnmatchedTitleController(
    private val currentUsers: CurrentUsers,
    private val unmatched: UnmatchedTitles,
    private val titles: CatalogTitles,
) {
    @GetMapping("/admin/unmatched-titles")
    @Operation(operationId = "adminListUnmatchedTitles")
    fun list(): List<UnmatchedTitle> {
        currentUsers.requirePermission(Permission.ADMIN)
        return views(unmatched.list())
    }

    @PostMapping("/admin/unmatched-titles/{id}/resolve")
    @Operation(operationId = "adminResolveUnmatchedTitle")
    fun resolve(
        @PathVariable id: Long,
        @Valid @RequestBody body: ResolveRequest,
    ): ResolveResult {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val (row, attached) = unmatched.resolve(id, body.tmdbId, admin.id)
        return ResolveResult(views(listOf(row)).single(), attached)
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
                resolvedTitle = r.resolvedTitleId?.let { resolved[it] },
                resolvedAt = r.resolvedAt,
            )
        }
    }
}
