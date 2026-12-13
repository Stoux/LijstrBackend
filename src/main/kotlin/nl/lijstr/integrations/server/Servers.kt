package nl.lijstr.integrations.server

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.net.URLEncoder

/**
 * Builds the client for a connection's kind. A bean, so tests can point it anywhere. Servers on
 * private addresses only with `lijstr.integrations.allow-private-hosts` ([HostPolicy]).
 */
@Component
class Servers(
    @Value("\${lijstr.integrations.allow-private-hosts:false}") allowPrivateHosts: Boolean,
) {
    private val policy = HostPolicy(allowPrivateHosts)

    fun media(
        kind: ConnectionKind,
        baseUrl: String,
        apiKey: String,
    ): MediaServer =
        when (kind) {
            ConnectionKind.JELLYFIN -> JellyfinServer(baseUrl, apiKey, policy)
            ConnectionKind.PLEX -> PlexServer(baseUrl, apiKey, policy)
            ConnectionKind.SEERR -> error("Seerr is not a media server")
        }

    fun seerr(
        baseUrl: String,
        apiKey: String,
    ) = SeerrServer(baseUrl, apiKey, policy)

    fun test(
        kind: ConnectionKind,
        baseUrl: String,
        apiKey: String,
    ): ServerInfo =
        if (kind ==
            ConnectionKind.SEERR
        ) {
            seerr(baseUrl, apiKey).test()
        } else {
            media(kind, baseUrl, apiKey).test()
        }
}

/** Where a title lives on a server, for the "Op Joris' Jellyfin" link. */
object ServerLinks {
    fun item(
        kind: ConnectionKind,
        baseUrl: String,
        serverId: String?,
        serverItemId: String,
    ): String? =
        when (kind) {
            ConnectionKind.JELLYFIN -> {
                "$baseUrl/web/#/details?id=$serverItemId" + (serverId?.let { "&serverId=${enc(it)}" } ?: "")
            }

            ConnectionKind.PLEX -> {
                serverId?.let {
                    "https://app.plex.tv/desktop/#!/server/$it/details?key=${enc(
                        "/library/metadata/$serverItemId",
                    )}"
                }
            }

            ConnectionKind.SEERR -> {
                null
            }
        }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
}
