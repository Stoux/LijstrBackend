package nl.lijstr.identity

import nl.lijstr.identity.account.UserRepository
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder
import java.time.OffsetDateTime

/** The logged-in, active user of this request. Permissions are read fresh from the database. */
data class CurrentUser(
    val id: Long,
    val username: String,
    val permissions: Set<Permission>,
    val lastSeenAt: OffsetDateTime?,
) {
    fun has(permission: Permission): Boolean = permission in permissions
}

@Component
class CurrentUsers(
    private val users: UserRepository,
) {
    /** Null when anonymous, or when the session belongs to a deactivated or deleted account. */
    fun current(): CurrentUser? {
        val name =
            SecurityContextHolder
                .getContext()
                .authentication
                ?.takeIf { it.isAuthenticated && it !is AnonymousAuthenticationToken }
                ?.name ?: return null
        val attributes = RequestContextHolder.getRequestAttributes()
        val cached = (attributes?.getAttribute(CACHE_KEY, RequestAttributes.SCOPE_REQUEST) as? Lookup)
        return cached?.takeIf { it.username == name }?.user ?: load(name).also {
            attributes?.setAttribute(CACHE_KEY, Lookup(name, it), RequestAttributes.SCOPE_REQUEST)
        }
    }

    private fun load(username: String): CurrentUser? =
        users.findByUsername(username)?.takeIf { it.active }?.let {
            CurrentUser(it.id, it.username, users.permissionsOf(it.id), it.lastSeenAt)
        }

    fun require(): CurrentUser = current() ?: throw ApiException(ErrorCode.UNAUTHENTICATED)

    fun requirePermission(permission: Permission): CurrentUser =
        require().also {
            if (!it.has(permission)) throw ApiException(ErrorCode.FORBIDDEN)
        }

    /** Drops the per-request cache, e.g. after the user's own permissions changed. */
    fun forget() {
        RequestContextHolder.getRequestAttributes()?.removeAttribute(CACHE_KEY, RequestAttributes.SCOPE_REQUEST)
    }

    private data class Lookup(
        val username: String,
        val user: CurrentUser?,
    )

    private companion object {
        const val CACHE_KEY = "nl.lijstr.identity.CurrentUser"
    }
}
