package nl.lijstr.identity

import java.time.OffsetDateTime

/** The logged-in user, as `GET /me` and every login flow return it. */
data class Me(
    val id: Long,
    val username: String,
    val displayName: String,
    val initials: String,
    /** Your own avatar colour `#rrggbb`; null = the default. */
    val color: String?,
    val email: String,
    /** A new address whose confirm link isn't used yet; null = none. */
    val pendingEmail: String?,
    val uiLang: String,
    val profilePublic: Boolean,
    val permissions: List<Permission>,
    val groups: List<GroupRef>,
    val hasPassword: Boolean,
    val passkeyCount: Int,
    /** Two-step login with an authenticator app is on. */
    val twoFactor: Boolean,
    /** Unused recovery codes; 0 when two-step login is off. */
    val recoveryCodesLeft: Int,
    /** Welkom: `new` (invite-made, not through it), `existing` (imported or older, hasn't seen it), `done`. */
    val onboarding: String,
    /** When the account was made (imported ones keep their old date). */
    val memberSince: OffsetDateTime,
)
