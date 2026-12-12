package nl.lijstr.admin.connections

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.integrations.ConnectionSummary
import nl.lijstr.integrations.ConnectionsOverview
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class AdminConnections(
    val connections: List<ConnectionSummary>,
    /** The owners. */
    val users: Map<Long, UserRef>,
)

@RestController
@Tag(name = "admin")
class AdminConnectionController(
    private val currentUsers: CurrentUsers,
    private val overview: ConnectionsOverview,
    private val users: UserDirectory,
) {
    @GetMapping("/admin/connections")
    @Operation(operationId = "adminConnections", summary = "Every media server connection, read-only")
    fun list(): AdminConnections {
        currentUsers.requirePermission(Permission.ADMIN)
        val all = overview.all()
        return AdminConnections(all, users.refs(all.map { it.ownerId }.distinct()).associateBy { it.id })
    }
}
