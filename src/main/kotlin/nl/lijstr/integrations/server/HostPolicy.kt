package nl.lijstr.integrations.server

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Where a server URL may point: only public addresses, so a connection can't be used to reach the
 * VPS itself, the Docker networks or a cloud metadata service. The host is resolved before every
 * call and every address it resolves to must be public. `lijstr.integrations.allow-private-hosts`
 * turns this off for a Lijstr next to its media server on a home network.
 */
class HostPolicy(
    private val allowPrivate: Boolean,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    fun check(baseUrl: String) {
        problem(baseUrl)?.let { (message, reason) -> throw ApiException(ErrorCode.CONNECTION_FAILED, message, reason) }
    }

    /** Why [baseUrl] is refused (message, reason), or null when it may be called. */
    private fun problem(baseUrl: String): Pair<String, String?>? {
        val uri = runCatching { URI(baseUrl) }.getOrNull()
        val host = uri?.host?.takeIf { uri.scheme in SCHEMES }
        val addresses =
            if (host == null ||
                allowPrivate
            ) {
                emptyList()
            } else {
                runCatching { resolve(host) }.getOrNull().orEmpty()
            }
        return when {
            host == null -> "Not an http(s) address" to null
            allowPrivate -> null
            addresses.isEmpty() -> "Unknown host" to null
            addresses.any(::internal) -> "Private and local addresses aren't allowed" to PRIVATE
            else -> null
        }
    }

    companion object {
        const val PRIVATE = "private_host"
        private val SCHEMES = setOf("http", "https")
        private const val BYTE = 0xff
        private const val CGNAT_FIRST = 100
        private const val CGNAT_SECOND_MASK = 0xc0
        private const val CGNAT_SECOND = 64
        private const val ULA_MASK = 0xfe
        private const val ULA = 0xfc

        /** Loopback, link-local, private (10/8, 172.16/12, 192.168/16, fc00::/7, 100.64/10), multicast, 0/8. */
        fun internal(address: InetAddress): Boolean {
            val b = address.address.map { it.toInt() and BYTE }
            val special =
                when (address) {
                    is Inet6Address -> b[0] and ULA_MASK == ULA
                    else -> b[0] == 0 || (b[0] == CGNAT_FIRST && b[1] and CGNAT_SECOND_MASK == CGNAT_SECOND)
                }
            return special || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
                address.isMulticastAddress || address.isAnyLocalAddress
        }
    }
}
