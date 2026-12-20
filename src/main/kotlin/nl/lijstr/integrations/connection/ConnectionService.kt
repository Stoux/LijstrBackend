package nl.lijstr.integrations.connection

import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUser
import nl.lijstr.integrations.library.ConnectionPointed
import nl.lijstr.integrations.secret.SecretBox
import nl.lijstr.integrations.secret.WebhookTokens
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.SeerrTarget
import nl.lijstr.integrations.server.ServerInfo
import nl.lijstr.integrations.server.ServerUser
import nl.lijstr.integrations.server.Servers
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service

/** A freshly made or regenerated webhook URL; the token in it is never shown again. */
data class WebhookUrl(
    val url: String,
)

/**
 * The owner's side: connections, the access list and the account mapping. Every call checks that
 * the current user owns the connection and still has the `integrations` permission.
 */
@Service
class ConnectionService(
    private val store: ConnectionStore,
    private val accounts: AccountStore,
    private val servers: Servers,
    private val secrets: SecretBox,
    private val visibility: VisibilityService,
    private val properties: LijstrProperties,
    private val audit: AuditLog,
    private val events: ApplicationEventPublisher,
) {
    /** The wizard's "Verbinding testen": nothing is stored. */
    fun test(
        kind: ConnectionKind,
        baseUrl: String,
        apiKey: String,
    ): ServerInfo = servers.test(kind, baseUrl, apiKey)

    /** Saves only after a passing test; media servers get a webhook URL and a first library scan. */
    fun create(
        owner: CurrentUser,
        kind: ConnectionKind,
        name: String,
        baseUrl: String,
        apiKey: String,
    ): Pair<Connection, WebhookUrl?> {
        requireSecrets()
        val info = test(kind, baseUrl, apiKey)
        val token = if (kind.mediaServer) WebhookTokens.generate() else null
        val id =
            store.insert(
                NewConnection(
                    owner.id,
                    kind,
                    name.trim(),
                    baseUrl,
                    apiKey,
                    token?.let(WebhookTokens::hash),
                    ConnectionSettings(serverId = info.serverId),
                ),
            )
        events.publishEvent(ConnectionPointed(id))
        return store.find(id)!! to token?.let(::webhookUrl)
    }

    fun mine(owner: CurrentUser): List<Connection> = store.ofOwner(owner.id)

    fun owned(
        owner: CurrentUser,
        id: Long,
    ): Connection = store.find(id)?.takeIf { it.ownerId == owner.id } ?: throw ApiException(ErrorCode.NOT_FOUND)

    /** A new URL or key is tested before it's stored, and scanned again: it may be another library. */
    fun update(
        owner: CurrentUser,
        id: Long,
        change: ConnectionChange,
    ): Connection {
        val c = owned(owner, id)
        if (change.baseUrl != null || change.apiKey != null) {
            requireSecrets()
            val info = test(c.kind, change.baseUrl ?: c.baseUrl, change.apiKey ?: store.apiKey(id))
            val settings = (change.settings ?: c.settings).copy(serverId = info.serverId)
            store.update(id, change.name?.trim(), change.baseUrl, change.apiKey, change.autoLog, settings)
            store.markOk(id)
            events.publishEvent(ConnectionPointed(id))
        } else {
            store.update(
                id,
                change.name?.trim(),
                null,
                null,
                change.autoLog,
                change.settings?.copy(serverId = c.settings.serverId),
            )
        }
        return store.find(id)!!
    }

    fun delete(
        owner: CurrentUser,
        id: Long,
    ) = store.delete(owned(owner, id).id)

    fun retest(
        owner: CurrentUser,
        id: Long,
    ): ServerInfo {
        val c = owned(owner, id)
        return test(c.kind, c.baseUrl, store.apiKey(c.id)).also { store.markOk(c.id) }
    }

    fun regenerateWebhook(
        owner: CurrentUser,
        id: Long,
    ): WebhookUrl {
        val c = owned(owner, id)
        if (!c.kind.mediaServer) throw ApiException(ErrorCode.BAD_REQUEST, "Seerr has no webhook")
        val token = WebhookTokens.generate()
        store.setWebhookToken(c.id, WebhookTokens.hash(token))
        return webhookUrl(token)
    }

    /** Pulls the server's accounts and refreshes the suggestions, then lists the mapping. */
    fun accounts(
        owner: CurrentUser,
        id: Long,
    ): List<AccountMapping> {
        val c = owned(owner, id)
        val key = store.apiKey(c.id)
        val serverUsers: List<ServerUser> =
            if (c.kind ==
                ConnectionKind.SEERR
            ) {
                servers.seerr(c.baseUrl, key).users()
            } else {
                servers.media(c.kind, c.baseUrl, key).users()
            }
        accounts.refresh(owner.id, c.kind, serverUsers, candidates(owner))
        return accounts.list(owner.id, c.kind)
    }

    fun mapAccount(
        owner: CurrentUser,
        id: Long,
        serverUserId: String,
        userId: Long?,
        state: MappingState,
    ): List<AccountMapping> {
        val c = owned(owner, id)
        if (state == MappingState.CONFIRMED && (userId == null || userId !in candidates(owner).map { it.id })) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Pick someone from your groups")
        }
        // One server account per person: confirming moves them off another account.
        val mappedElsewhere = userId?.let { accounts.serverUserOf(owner.id, c.kind, it) }
        if (state == MappingState.CONFIRMED && mappedElsewhere != null && mappedElsewhere != serverUserId) {
            accounts.set(owner.id, c.kind, mappedElsewhere, null, MappingState.SUGGESTED)
        }
        val target = if (state == MappingState.REJECTED) null else userId
        if (!accounts.set(owner.id, c.kind, serverUserId, target, state)) throw ApiException(ErrorCode.NOT_FOUND)
        if (state != MappingState.SUGGESTED) {
            // Linking a server account decides whose watches get logged: the audit log shows it (OPEN-QUESTIONS §28).
            audit.record(
                owner.id,
                "account.${state.db}",
                AuditTarget("connection", c.id),
                after = mapOf("serverUserId" to serverUserId, "userId" to target),
            )
        }
        return accounts.list(owner.id, c.kind)
    }

    fun access(
        owner: CurrentUser,
        id: Long,
    ): List<Long> = store.access(owned(owner, id).id)

    /** Only people from the owner's groups; the owner always has access and isn't listed. */
    fun setAccess(
        owner: CurrentUser,
        id: Long,
        userIds: Set<Long>,
    ): List<Long> {
        val c = owned(owner, id)
        val allowed = candidates(owner).map { it.id }.toSet()
        if (!allowed.containsAll(userIds)) throw ApiException(ErrorCode.BAD_REQUEST, "Only people from your groups")
        store.setAccess(c.id, userIds - owner.id)
        return store.access(c.id)
    }

    /** Seerr's Radarr / Sonarr servers with profiles and folders, for the "Aanvragen" step. */
    fun seerrTargets(
        owner: CurrentUser,
        id: Long,
        show: Boolean,
    ): List<SeerrTarget> {
        val c = owned(owner, id)
        if (c.kind != ConnectionKind.SEERR) throw ApiException(ErrorCode.BAD_REQUEST, "Not a Seerr connection")
        return servers.seerr(c.baseUrl, store.apiKey(c.id)).targets(show)
    }

    /** People in the owner's groups (and the owner): who can be mapped or put on the access list. */
    fun candidates(owner: CurrentUser): List<Candidate> {
        val people =
            visibility
                .viewerGroups(owner.id)
                .flatMap { visibility.visibleMembers(owner.id, it.id) }
                .toSet() + owner.id
        return accounts.candidates(people)
    }

    private fun webhookUrl(token: String) = WebhookUrl(properties.link("/api/v1/webhooks/$token"))

    private fun requireSecrets() {
        if (!secrets.enabled) throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "LIJSTR_APP_KEY is not set")
    }
}

data class ConnectionChange(
    val name: String? = null,
    val baseUrl: String? = null,
    val apiKey: String? = null,
    val autoLog: Boolean? = null,
    val settings: ConnectionSettings? = null,
)
