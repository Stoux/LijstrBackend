package nl.lijstr.integrations

import java.time.OffsetDateTime

/** One media server connection as the admin overview shows it: no secrets, no address. */
data class ConnectionSummary(
    val id: Long,
    /** jellyfin, plex or seerr. */
    val kind: String,
    val name: String,
    val ownerId: Long,
    val autoLog: Boolean,
    val webhook: Boolean,
    /** People on the access list besides the owner. */
    val access: Int,
    /** Server accounts confirmed to a Lijstr user. */
    val mappedAccounts: Int,
    val lastSyncAt: OffsetDateTime?,
    val lastOkAt: OffsetDateTime?,
    val lastEventAt: OffsetDateTime?,
    /** Reached in the last two days. */
    val healthy: Boolean,
)

/** Every connection, for the admin "Koppelingen" overview (read-only). */
interface ConnectionsOverview {
    fun all(): List<ConnectionSummary>
}
