package nl.lijstr.identity

/** The logged-in user, as `GET /me` and every login flow return it. */
data class Me(
    val id: Long,
    val username: String,
    val displayName: String,
    val initials: String,
    val email: String,
    val uiLang: String,
    val profilePublic: Boolean,
    val permissions: List<Permission>,
    val groups: List<GroupRef>,
    val hasPassword: Boolean,
    val passkeyCount: Int,
)
