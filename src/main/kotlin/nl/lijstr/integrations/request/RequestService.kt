package nl.lijstr.integrations.request

import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.integrations.MediaRequests
import nl.lijstr.integrations.RequestPlaced
import nl.lijstr.integrations.RequestTarget
import nl.lijstr.integrations.connection.AccountStore
import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.SeerrDefaults
import nl.lijstr.integrations.server.SeerrRequest
import nl.lijstr.integrations.server.Servers
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Service

@Service
class RequestService(
    private val connections: ConnectionStore,
    private val accounts: AccountStore,
    private val servers: Servers,
    private val titles: CatalogTitles,
    private val users: UserDirectory,
) : MediaRequests {
    override fun requestTargets(userId: Long): List<RequestTarget> =
        connections.usableBy(userId, ConnectionKind.SEERR).map { c ->
            RequestTarget(
                c.id,
                c.name,
                c.ownerId,
                accounts.serverUserOf(c.ownerId, ConnectionKind.SEERR, userId) != null,
            )
        }

    override fun request(
        userId: Long,
        titleId: Long,
        connectionId: Long?,
        seasons: List<Int>,
    ): RequestPlaced {
        val title = requestable(userId, titleId)
        val show = title.kind == TitleKind.SHOW.db
        val (c, seerrUser) = target(userId, connectionId)
        val defaults = (if (show) c.settings.showDefaults else c.settings.movieDefaults) ?: SeerrDefaults()
        val result =
            servers
                .seerr(c.baseUrl, connections.apiKey(c.id))
                .request(SeerrRequest(title.tmdbId.toLong(), show, seasons, seerrUser, defaults))
        return RequestPlaced(c.id, result.id, STATUS[result.status] ?: "pending")
    }

    /** The title, when it exists and the user may see its kind. */
    private fun requestable(
        userId: Long,
        titleId: Long,
    ): TitleSummary {
        val title = titles.summaries(listOf(titleId), Lang.EN)[titleId] ?: throw ApiException(ErrorCode.NOT_FOUND)
        val needed = if (title.kind == TitleKind.SHOW.db) Permission.SHOWS else Permission.MOVIES
        if (needed !in
            users.facts(listOf(userId))[userId]?.permissions.orEmpty()
        ) {
            throw ApiException(ErrorCode.FORBIDDEN)
        }
        return title
    }

    /** The Seerr connection to use and the user's Seerr id on it. */
    private fun target(
        userId: Long,
        connectionId: Long?,
    ): Pair<Connection, Int> {
        val targets = connections.usableBy(userId, ConnectionKind.SEERR)
        val c =
            (if (connectionId == null) targets.singleOrNull() else targets.firstOrNull { it.id == connectionId })
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        val seerrUser =
            accounts.serverUserOf(c.ownerId, ConnectionKind.SEERR, userId)?.toIntOrNull()
                ?: throw ApiException(ErrorCode.NOT_MAPPED)
        return c to seerrUser
    }

    private companion object {
        val STATUS = mapOf(1 to "pending", 2 to "approved", 3 to "declined")
    }
}
