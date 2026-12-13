package nl.lijstr.identity.account

import java.time.OffsetDateTime

data class UserAccount(
    val id: Long,
    val username: String,
    val displayName: String,
    val initials: String?,
    val email: String,
    val passwordHash: String?,
    val uiLang: String,
    val profilePublic: Boolean,
    val createdAt: OffsetDateTime,
    val lastSeenAt: OffsetDateTime?,
    val deactivatedAt: OffsetDateTime?,
    /** new, existing or done. */
    val onboarding: String = "done",
    /** Avatar colour `#rrggbb`; null = derived. */
    val color: String? = null,
) {
    val active: Boolean get() = deactivatedAt == null
}
