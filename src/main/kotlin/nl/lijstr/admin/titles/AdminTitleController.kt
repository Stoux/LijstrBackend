package nl.lijstr.admin.titles

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Positive
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class PairRequest(
    @field:Positive val a: Long,
    @field:Positive val b: Long,
)

data class MergeRequest(
    @field:Positive val keep: Long,
    @field:Positive val drop: Long,
)

data class RematchRequest(
    @field:Positive val tmdbId: Long,
)

@RestController
@Tag(name = "admin")
class AdminTitleController(
    private val currentUsers: CurrentUsers,
    private val admin: TitleAdmin,
    private val sync: CatalogSync,
    private val titles: CatalogTitles,
) {
    @GetMapping("/admin/titles/duplicates")
    @Operation(operationId = "adminDuplicateTitles", summary = "Films that look like the same one")
    fun duplicates(): List<Duplicate> {
        requireAdmin()
        return admin.duplicates()
    }

    @PostMapping("/admin/titles/duplicates/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminDismissDuplicate", summary = "Geen dubbele")
    fun dismiss(
        @Valid @RequestBody body: PairRequest,
    ) {
        admin.dismiss(body.a, body.b, requireAdmin())
    }

    @PostMapping("/admin/titles/merge")
    @Operation(operationId = "adminMergeTitles", summary = "Samenvoegen: everything on drop moves to keep")
    fun merge(
        @Valid @RequestBody body: MergeRequest,
    ): MergeResult = admin.merge(body.keep, body.drop, requireAdmin())

    @PostMapping("/admin/titles/{id}/refresh")
    @Operation(operationId = "adminRefreshTitle", summary = "Fetch the title from TMDB again now")
    fun refresh(
        @PathVariable id: Long,
    ): TitleSummary {
        requireAdmin()
        return admin.refresh(id)
    }

    @PostMapping("/admin/titles/{id}/rematch")
    @Operation(operationId = "adminRematchTitle", summary = "Verkeerde match herstellen: switch to another TMDB movie")
    fun rematch(
        @PathVariable id: Long,
        @Valid @RequestBody body: RematchRequest,
    ): TitleSummary = admin.rematch(id, body.tmdbId, requireAdmin())

    @GetMapping("/admin/titles/by-tmdb/{tmdbId}")
    @Operation(operationId = "adminTitleByTmdb", summary = "Our film on that TMDB id, to merge with after a tmdb_taken")
    fun byTmdb(
        @PathVariable tmdbId: Long,
    ): TitleSummary {
        requireAdmin()
        val id = sync.existing(TitleKind.MOVIE, tmdbId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return titles.summaries(listOf(id), Lang.NL).getValue(id)
    }

    private fun requireAdmin(): Long = currentUsers.requirePermission(Permission.ADMIN).id
}
