package nl.lijstr.identity.account

import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.platform.jooq.Tables.APP_USER
import org.jooq.DSLContext
import org.jooq.Field
import org.springframework.stereotype.Repository

/** The parts of an account you set for yourself in Settings and Welkom: avatar and onboarding. */
@Repository
class AccountLook(
    private val db: DSLContext,
    private val versions: ContentVersions,
) {
    /** Avatar initials and colour; null leaves it, empty goes back to the default. */
    fun update(
        id: Long,
        initials: String?,
        color: String?,
    ) {
        val changes =
            buildMap<Field<*>, Any?> {
                initials?.let { put(APP_USER.INITIALS, it.uppercase().ifEmpty { null }) }
                color?.let { put(APP_USER.COLOR, it.lowercase().ifEmpty { null }) }
            }
        if (changes.isEmpty()) return
        db
            .update(APP_USER)
            .set(changes)
            .where(APP_USER.ID.eq(id))
            .execute()
        // Initials and colours show in every list's people.
        versions.bumpAll()
    }

    fun finishOnboarding(id: Long) {
        db
            .update(APP_USER)
            .set(APP_USER.ONBOARDING, "done")
            .where(APP_USER.ID.eq(id))
            .execute()
    }
}
