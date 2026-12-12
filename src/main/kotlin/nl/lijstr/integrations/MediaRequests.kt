package nl.lijstr.integrations

/** A Seerr connection someone may request through. */
data class RequestTarget(
    val connectionId: Long,
    val name: String,
    val ownerId: Long,
    /** False when the owner hasn't linked this user to a Seerr account yet; requesting then fails. */
    val linked: Boolean,
)

data class RequestPlaced(
    val connectionId: Long,
    /** Seerr's request id. */
    val requestId: Long?,
    /** pending, approved or declined, as Seerr decided (quotas and approval stay there). */
    val status: String,
)

/** "Aanvragen" for other modules: requests go to Seerr as the user's linked Seerr account. */
interface MediaRequests {
    fun requestTargets(userId: Long): List<RequestTarget>

    /** Seasons for shows; empty = all. Without [connectionId] the user's only target is used. */
    fun request(
        userId: Long,
        titleId: Long,
        connectionId: Long?,
        seasons: List<Int>,
    ): RequestPlaced
}
