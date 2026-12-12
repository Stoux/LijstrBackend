package nl.lijstr.integrations

/** A copy of a title on a media server the viewer may use ("Op Joris' Jellyfin"). */
data class ServerCopy(
    val connectionId: Long,
    val connectionName: String,
    /** jellyfin or plex. */
    val kind: String,
    val ownerId: Long,
    /** Opens the title on the server; null when the server id isn't known yet. */
    val link: String?,
)

/** "Op server" for other modules (the films overlay, title pages). */
interface ServerLibrary {
    /** Per title id, the servers that have it among those [viewerId] owns or is on the access list of. */
    fun serverAvailability(
        titleIds: Collection<Long>,
        viewerId: Long,
    ): Map<Long, List<ServerCopy>>
}
