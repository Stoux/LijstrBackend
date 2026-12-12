package nl.lijstr.groups.group

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

data class Group(
    val id: Long,
    val slug: String,
    val name: String,
    val public: Boolean,
    val moviesEnabled: Boolean,
    val showsEnabled: Boolean,
    val members: List<UserRef>,
)

@Component
class GroupViews(
    private val groups: GroupRepository,
    private val users: UserDirectory,
) {
    /** Initials are made unique among all members, then the list is cut to [visibleMemberIds]. */
    fun view(
        group: GroupRow,
        visibleMemberIds: Set<Long> = groups.memberIds(group.id),
    ): Group {
        val members = users.refs(groups.memberIds(group.id)).filter { it.id in visibleMemberIds }
        return Group(group.id, group.slug, group.name, group.public, group.moviesEnabled, group.showsEnabled, members)
    }
}

@RestController
@Tag(name = "groups")
class GroupController(
    private val groups: GroupRepository,
    private val visibility: VisibilityService,
    private val currentUsers: CurrentUsers,
    private val views: GroupViews,
) {
    @GetMapping("/groups/{slug}")
    @Operation(
        operationId = "getGroup",
        summary = "A group with its members; private groups you're not in are a 404, same as unknown ones",
    )
    fun get(
        @PathVariable slug: String,
    ): ResponseEntity<Group> {
        val viewer = currentUsers.current()?.id
        val group =
            groups.findBySlug(slug)?.takeIf { visibility.canSeeGroup(viewer, it.id) }
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        // Visible to anyone with the link, but friends' names stay out of search engines.
        return ResponseEntity
            .ok()
            .header("X-Robots-Tag", "noindex")
            .body(views.view(group, visibility.visibleMembers(viewer, group.id)))
    }
}
