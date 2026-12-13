package nl.lijstr.groups.group

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

private const val SLUG_PATTERN = "^[a-z0-9]+(-[a-z0-9]+)*$"

data class CreateGroupRequest(
    @field:NotBlank @field:Size(max = 60) val name: String,
    @field:NotBlank @field:Size(max = 60) @field:Pattern(regexp = SLUG_PATTERN) val slug: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val public: Boolean = false,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val moviesEnabled: Boolean = true,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val showsEnabled: Boolean = true,
)

data class UpdateGroupRequest(
    @field:Size(min = 1, max = 60) val name: String? = null,
    @field:Size(min = 1, max = 60) @field:Pattern(regexp = SLUG_PATTERN) val slug: String? = null,
    val public: Boolean? = null,
    val moviesEnabled: Boolean? = null,
    val showsEnabled: Boolean? = null,
)

/** Only the site admin creates groups and manages membership. */
@RestController
@Tag(name = "admin")
class AdminGroupController(
    private val currentUsers: CurrentUsers,
    private val groups: GroupRepository,
    private val users: UserDirectory,
    private val views: GroupViews,
    private val audit: AuditLog,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @GetMapping("/admin/groups")
    @Operation(operationId = "adminListGroups")
    fun list(): List<Group> {
        currentUsers.requirePermission(Permission.ADMIN)
        return groups.findAll().map { views.view(it) }
    }

    @PostMapping("/admin/groups")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(operationId = "adminCreateGroup")
    fun create(
        @Valid @RequestBody body: CreateGroupRequest,
    ): Group {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        if (groups.slugTaken(body.slug)) throw slugTaken()
        val id =
            groups.insert(
                GroupChanges(body.name.trim(), body.slug, body.public, body.moviesEnabled, body.showsEnabled),
            )
        audit.record(admin.id, "group.create", AuditTarget("group", id), after = groups.findById(id)?.let(::settings))
        return view(id)
    }

    @PatchMapping("/admin/groups/{id}")
    @Transactional
    @Operation(operationId = "adminUpdateGroup")
    fun update(
        @PathVariable id: Long,
        @Valid @RequestBody body: UpdateGroupRequest,
    ): Group {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val before = groups.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (body.slug != null && groups.slugTaken(body.slug, exceptId = id)) throw slugTaken()
        groups.update(
            id,
            GroupChanges(body.name?.trim(), body.slug, body.public, body.moviesEnabled, body.showsEnabled),
        )
        val after = groups.findById(id)
        if (after != null && after != before) {
            audit.record(admin.id, "group.settings", AuditTarget("group", id), settings(before), settings(after))
        }
        return view(id)
    }

    @PutMapping("/admin/groups/{id}/members/{userId}")
    @Operation(operationId = "adminAddGroupMember")
    fun addMember(
        @PathVariable id: Long,
        @PathVariable userId: Long,
    ): Group {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        groups.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (!users.exists(userId)) throw ApiException(ErrorCode.NOT_FOUND)
        if (!groups.isMember(id, userId)) {
            groups.addMember(id, userId)
            audit.record(admin.id, "group.member.add", AuditTarget("group", id), after = mapOf("userId" to userId))
        }
        return view(id)
    }

    @DeleteMapping("/admin/groups/{id}/members/{userId}")
    @Operation(operationId = "adminRemoveGroupMember")
    fun removeMember(
        @PathVariable id: Long,
        @PathVariable userId: Long,
    ): Group {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        groups.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (groups.isMember(id, userId)) {
            groups.removeMember(id, userId)
            audit.record(admin.id, "group.member.remove", AuditTarget("group", id), before = mapOf("userId" to userId))
        }
        return view(id)
    }

    /** Empty groups only (no members, nothing on the list), so test groups can go; real ones can't by accident. */
    @DeleteMapping("/admin/groups/{id}")
    @Operation(operationId = "adminDeleteGroup", summary = "Delete an empty group (no members, no titles)")
    fun delete(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val group = groups.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val refused =
            when {
                groups.inUse(id) -> "group_not_empty"
                !deleted(id) -> "group_in_use"
                else -> null
            }
        refused?.let { throw ApiException(ErrorCode.CONFLICT, "Members, titles, lists, nights or stats left", it) }
        audit.record(admin.id, "group.delete", AuditTarget("group", id), before = settings(group))
        return ResponseEntity.noContent().build()
    }

    /** False when lists, movie nights or stats still point at it. */
    private fun deleted(id: Long): Boolean =
        try {
            transactions.executeWithoutResult { groups.delete(id) }
            true
        } catch (e: DataIntegrityViolationException) {
            log.info("Group {} still in use: {}", id, e.mostSpecificCause.message)
            false
        }

    private fun settings(group: GroupRow): Map<String, Any?> =
        mapOf(
            "name" to group.name,
            "slug" to group.slug,
            "public" to group.public,
            "moviesEnabled" to group.moviesEnabled,
            "showsEnabled" to group.showsEnabled,
        )

    private fun view(id: Long) = views.view(groups.findById(id) ?: throw ApiException(ErrorCode.NOT_FOUND))

    private fun slugTaken() = ApiException(ErrorCode.BAD_REQUEST, "Slug already in use", "slug_taken")
}
