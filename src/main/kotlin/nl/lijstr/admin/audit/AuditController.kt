package nl.lijstr.admin.audit

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

data class AuditPage(
    val entries: List<AuditEntry>,
    /** Actors and user targets. */
    val users: Map<Long, UserRef>,
    /** Title targets. */
    val titles: Map<Long, TitleSummary>,
)

@RestController
@Tag(name = "admin")
class AuditController(
    private val currentUsers: CurrentUsers,
    private val entries: AuditEntries,
    private val users: UserDirectory,
    private val titles: CatalogTitles,
) {
    @GetMapping("/admin/audit")
    @Operation(
        operationId = "adminAuditLog",
        summary = "Admin actions, newest first; area = user | title | account | ...",
    )
    fun list(
        @RequestParam(required = false) area: String?,
        @RequestParam(required = false) before: Long?,
    ): AuditPage {
        currentUsers.requirePermission(Permission.ADMIN)
        return page(entries.list(area, before, PAGE))
    }

    @PostMapping("/admin/audit/{id}/undo")
    @Operation(operationId = "adminUndoAudit", summary = "Terugdraaien; returns the undo's own entry")
    fun undo(
        @PathVariable id: Long,
    ): AuditPage {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        return page(listOf(entries.undo(id, admin.id)))
    }

    private fun page(list: List<AuditEntry>): AuditPage {
        val userIds =
            list.mapNotNull { it.actorId } + list.filter { it.target.kind == "user" }.mapNotNull { it.target.id }
        val titleIds = list.filter { it.target.kind == "title" }.mapNotNull { it.target.id }
        return AuditPage(
            list,
            users.refs(userIds.distinct()).associateBy {
                it.id
            },
            titles.summaries(titleIds.distinct(), Lang.NL),
        )
    }

    private companion object {
        const val PAGE = 50
    }
}
