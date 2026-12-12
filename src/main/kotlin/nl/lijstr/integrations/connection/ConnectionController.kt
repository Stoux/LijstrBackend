package nl.lijstr.integrations.connection

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.integrations.library.LibrarySync
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.SeerrTarget
import nl.lijstr.integrations.server.ServerInfo
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

private const val URL_PATTERN = "^https?://.+"

data class TestRequest(
    val kind: ConnectionKind,
    @field:Pattern(regexp = URL_PATTERN) val baseUrl: String,
    @field:NotBlank val apiKey: String,
)

data class CreateConnectionRequest(
    val kind: ConnectionKind,
    @field:NotBlank @field:Size(max = 60) val name: String,
    @field:Pattern(regexp = URL_PATTERN) val baseUrl: String,
    @field:NotBlank val apiKey: String,
)

data class UpdateConnectionRequest(
    @field:Size(min = 1, max = 60) val name: String? = null,
    @field:Pattern(regexp = URL_PATTERN) val baseUrl: String? = null,
    @field:Size(min = 1) val apiKey: String? = null,
    val autoLog: Boolean? = null,
    /** Seerr request defaults; the server id is kept from the last test. */
    val settings: ConnectionSettings? = null,
)

data class ConnectionView(
    val id: Long,
    val kind: ConnectionKind,
    val name: String,
    val baseUrl: String,
    val autoLog: Boolean,
    val settings: ConnectionSettings,
    val hasWebhook: Boolean,
    val libraryItems: Int,
    val lastSyncAt: OffsetDateTime?,
    val lastOkAt: OffsetDateTime?,
    /** The wizard's last step waits for this to be set. */
    val lastEventAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
)

data class CreatedConnection(
    val connection: ConnectionView,
    /** Shown once; null for Seerr. */
    val webhookUrl: String?,
)

data class AccountView(
    val serverUserId: String,
    val serverUserName: String,
    /** The suggested or confirmed Lijstr user. */
    val user: UserRef?,
    val state: MappingState,
)

data class MapAccountRequest(
    val userId: Long?,
    val state: MappingState,
)

data class AccessRequest(
    val userIds: Set<Long>,
)

data class SyncResult(
    val items: Int,
    val removed: Int,
)

/** The owner's integration screens: the new-connection wizard and the edit page. */
@RestController
@Tag(name = "integrations")
class ConnectionController(
    private val currentUsers: CurrentUsers,
    private val connections: ConnectionService,
    private val sync: LibrarySync,
    private val users: UserDirectory,
) {
    @PostMapping("/connections/test")
    @Operation(operationId = "testConnection", summary = "Test a server before saving it")
    fun test(
        @Valid @RequestBody body: TestRequest,
    ): ServerInfo {
        owner()
        return connections.test(body.kind, body.baseUrl, body.apiKey)
    }

    @GetMapping("/connections")
    @Operation(operationId = "listConnections")
    fun list(): List<ConnectionView> = connections.mine(owner()).map(::view)

    @PostMapping("/connections")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createConnection", summary = "Save a connection after a passing test")
    fun create(
        @Valid @RequestBody body: CreateConnectionRequest,
    ): CreatedConnection {
        val (c, url) = connections.create(owner(), body.kind, body.name, body.baseUrl, body.apiKey)
        return CreatedConnection(view(c), url?.url)
    }

    @GetMapping("/connections/{id}")
    @Operation(operationId = "getConnection")
    fun get(
        @PathVariable id: Long,
    ): ConnectionView = view(connections.owned(owner(), id))

    @PatchMapping("/connections/{id}")
    @Operation(operationId = "updateConnection", summary = "A new URL or API key is tested first")
    fun update(
        @PathVariable id: Long,
        @Valid @RequestBody body: UpdateConnectionRequest,
    ): ConnectionView =
        view(
            connections.update(
                owner(),
                id,
                ConnectionChange(body.name, body.baseUrl, body.apiKey, body.autoLog, body.settings),
            ),
        )

    @DeleteMapping("/connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteConnection")
    fun delete(
        @PathVariable id: Long,
    ) = connections.delete(owner(), id)

    @PostMapping("/connections/{id}/test")
    @Operation(operationId = "retestConnection")
    fun retest(
        @PathVariable id: Long,
    ): ServerInfo = connections.retest(owner(), id)

    @PostMapping("/connections/{id}/webhook")
    @Operation(operationId = "regenerateWebhook", summary = "A new webhook URL; the old one stops working")
    fun regenerateWebhook(
        @PathVariable id: Long,
    ): WebhookUrl = connections.regenerateWebhook(owner(), id)

    @GetMapping("/connections/candidates")
    @Operation(operationId = "listConnectionCandidates", summary = "People from your groups, for mapping and access")
    fun candidates(): List<UserRef> = users.refs(connections.candidates(owner()).map { it.id })

    @GetMapping("/connections/{id}/accounts")
    @Operation(
        operationId = "listConnectionAccounts",
        summary = "Server accounts with suggested or confirmed Lijstr users",
    )
    fun accounts(
        @PathVariable id: Long,
    ): List<AccountView> = accountViews(connections.accounts(owner(), id))

    @PutMapping("/connections/{id}/accounts/{serverUserId}")
    @Operation(operationId = "mapConnectionAccount", summary = "Confirm, change or reject a mapping")
    fun mapAccount(
        @PathVariable id: Long,
        @PathVariable serverUserId: String,
        @RequestBody body: MapAccountRequest,
    ): List<AccountView> = accountViews(connections.mapAccount(owner(), id, serverUserId, body.userId, body.state))

    @GetMapping("/connections/{id}/access")
    @Operation(operationId = "getConnectionAccess")
    fun access(
        @PathVariable id: Long,
    ): List<UserRef> = users.refs(connections.access(owner(), id))

    @PutMapping("/connections/{id}/access")
    @Operation(operationId = "setConnectionAccess")
    fun setAccess(
        @PathVariable id: Long,
        @RequestBody body: AccessRequest,
    ): List<UserRef> = users.refs(connections.setAccess(owner(), id, body.userIds))

    @GetMapping("/connections/{id}/seerr-targets")
    @Operation(operationId = "listSeerrTargets", summary = "Seerr's Radarr / Sonarr servers, profiles and folders")
    fun seerrTargets(
        @PathVariable id: Long,
        @RequestParam(defaultValue = "false") show: Boolean,
    ): List<SeerrTarget> = connections.seerrTargets(owner(), id, show)

    @PostMapping("/connections/{id}/sync")
    @Operation(operationId = "syncConnectionLibrary", summary = "Full library scan now")
    fun syncNow(
        @PathVariable id: Long,
    ): SyncResult {
        val (items, removed) = sync.sync(connections.owned(owner(), id))
        return SyncResult(items, removed)
    }

    private fun owner() = currentUsers.requirePermission(Permission.INTEGRATIONS)

    private fun view(c: Connection) =
        ConnectionView(
            c.id,
            c.kind,
            c.name,
            c.baseUrl,
            c.autoLog,
            c.settings,
            c.hasWebhook,
            sync.count(c.id),
            c.lastSyncAt,
            c.lastOkAt,
            c.lastEventAt,
            c.createdAt,
        )

    private fun accountViews(list: List<AccountMapping>): List<AccountView> {
        val refs = users.refs(list.mapNotNull { it.userId }).associateBy { it.id }
        return list.map { AccountView(it.serverUserId, it.serverUserName, it.userId?.let(refs::get), it.state) }
    }
}
