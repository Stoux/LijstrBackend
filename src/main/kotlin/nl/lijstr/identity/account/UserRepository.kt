package nl.lijstr.identity.account

import nl.lijstr.identity.Permission
import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.platform.db.eqCitext
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.PASSKEY
import nl.lijstr.platform.jooq.Tables.USER_PERMISSION
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import nl.lijstr.platform.jooq.tables.records.AppUserRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

@Repository
class UserRepository(
    private val db: DSLContext,
    private val versions: ContentVersions,
) {
    fun findById(id: Long): UserAccount? =
        db
            .selectFrom(APP_USER)
            .where(APP_USER.ID.eq(id))
            .fetchOne()
            ?.toAccount()

    fun findByUsername(username: String): UserAccount? =
        db
            .selectFrom(APP_USER)
            .where(APP_USER.USERNAME.eqCitext(username))
            .fetchOne()
            ?.toAccount()

    fun findByEmail(email: String): UserAccount? =
        db
            .selectFrom(APP_USER)
            .where(APP_USER.EMAIL.eqCitext(email))
            .fetchOne()
            ?.toAccount()

    /** Username or e-mail, case-insensitive. */
    fun findByLogin(login: String): UserAccount? =
        db
            .selectFrom(APP_USER)
            .where(APP_USER.USERNAME.eqCitext(login).or(APP_USER.EMAIL.eqCitext(login)))
            .fetchOne()
            ?.toAccount()

    fun findAll(): List<UserAccount> =
        db
            .selectFrom(APP_USER)
            .orderBy(APP_USER.DISPLAY_NAME)
            .fetch()
            .map { it.toAccount() }

    fun findAll(ids: Collection<Long>): List<UserAccount> =
        db
            .selectFrom(APP_USER)
            .where(APP_USER.ID.`in`(ids))
            .fetch()
            .map { it.toAccount() }

    fun usernameTaken(username: String): Boolean = db.fetchExists(APP_USER, APP_USER.USERNAME.eqCitext(username))

    fun emailTaken(
        email: String,
        exceptUserId: Long? = null,
    ): Boolean =
        db.fetchExists(
            APP_USER,
            APP_USER.EMAIL.eqCitext(email).and(exceptUserId?.let { APP_USER.ID.ne(it) } ?: DSL.noCondition()),
        )

    /** Creates the user with a default settings row. */
    fun insert(account: NewAccount): Long {
        val id =
            db
                .insertInto(APP_USER)
                .set(APP_USER.USERNAME, account.username)
                .set(APP_USER.DISPLAY_NAME, account.displayName)
                .set(APP_USER.EMAIL, account.email)
                .set(APP_USER.PASSWORD_HASH, account.passwordHash)
                .set(APP_USER.UI_LANG, account.uiLang)
                // Accounts made here (invites, admin) start at Welkom; imported ones come in as existing.
                .set(APP_USER.ONBOARDING, "new")
                .returning(APP_USER.ID)
                .fetchOne()!!
                .id
        db.insertInto(USER_SETTING).set(USER_SETTING.USER_ID, id).execute()
        return id
    }

    fun updateProfile(
        id: Long,
        displayName: String?,
        email: String?,
        uiLang: String?,
        profilePublic: Boolean?,
    ) {
        val changes =
            buildMap {
                displayName?.let { put(APP_USER.DISPLAY_NAME, it) }
                email?.let { put(APP_USER.EMAIL, it) }
                uiLang?.let { put(APP_USER.UI_LANG, it) }
                profilePublic?.let { put(APP_USER.PROFILE_PUBLIC, it) }
            }
        if (changes.isNotEmpty()) {
            db
                .update(APP_USER)
                .set(changes)
                .where(APP_USER.ID.eq(id))
                .execute()
            versions.bumpAll()
        }
    }

    fun updatePasswordHash(
        id: Long,
        hash: String,
    ) {
        db
            .update(APP_USER)
            .set(APP_USER.PASSWORD_HASH, hash)
            .where(APP_USER.ID.eq(id))
            .execute()
    }

    fun setDeactivated(
        id: Long,
        deactivatedAt: OffsetDateTime?,
    ) {
        db
            .update(APP_USER)
            .set(APP_USER.DEACTIVATED_AT, deactivatedAt)
            .where(APP_USER.ID.eq(id))
            .execute()
        versions.bumpAll()
    }

    fun touchLastSeen(
        id: Long,
        at: OffsetDateTime,
    ) {
        db
            .update(APP_USER)
            .set(APP_USER.LAST_SEEN_AT, at)
            .where(APP_USER.ID.eq(id))
            .execute()
    }

    fun permissionsOf(ids: Collection<Long>): Map<Long, Set<Permission>> =
        db
            .select(USER_PERMISSION.USER_ID, USER_PERMISSION.PERMISSION)
            .from(USER_PERMISSION)
            .where(USER_PERMISSION.USER_ID.`in`(ids))
            .fetchGroups(USER_PERMISSION.USER_ID, USER_PERMISSION.PERMISSION)
            .mapValues { (_, codes) -> codes.map(Permission::fromCode).toSet() }

    fun permissionsOf(id: Long): Set<Permission> = permissionsOf(listOf(id))[id].orEmpty()

    fun replacePermissions(
        id: Long,
        permissions: Set<Permission>,
        grantedBy: Long?,
    ) {
        val codes = permissions.map { it.code }
        db
            .deleteFrom(
                USER_PERMISSION,
            ).where(USER_PERMISSION.USER_ID.eq(id), USER_PERMISSION.PERMISSION.notIn(codes))
            .execute()
        codes.forEach { code ->
            db
                .insertInto(USER_PERMISSION)
                .set(USER_PERMISSION.USER_ID, id)
                .set(USER_PERMISSION.PERMISSION, code)
                .set(USER_PERMISSION.GRANTED_BY, grantedBy)
                .onConflictDoNothing()
                .execute()
        }
        versions.bumpAll()
    }

    fun passkeyCount(id: Long): Int = db.fetchCount(PASSKEY, PASSKEY.USER_ID.eq(id))

    fun includingSpecials(ids: Collection<Long>): Set<Long> =
        if (ids.isEmpty()) {
            emptySet()
        } else {
            db
                .select(USER_SETTING.USER_ID)
                .from(USER_SETTING)
                .where(USER_SETTING.USER_ID.`in`(ids), USER_SETTING.INCLUDE_SPECIALS_DEFAULT.isTrue)
                .fetchSet(USER_SETTING.USER_ID)
        }

    private fun AppUserRecord.toAccount() =
        UserAccount(
            id = id,
            username = username,
            displayName = displayName,
            initials = initials,
            email = email,
            passwordHash = passwordHash,
            uiLang = uiLang,
            profilePublic = profilePublic,
            createdAt = createdAt,
            lastSeenAt = lastSeenAt,
            deactivatedAt = deactivatedAt,
            onboarding = onboarding,
        )

    fun finishOnboarding(id: Long) {
        db
            .update(APP_USER)
            .set(APP_USER.ONBOARDING, DONE)
            .where(APP_USER.ID.eq(id))
            .execute()
    }

    private companion object {
        const val DONE = "done"
    }
}

data class NewAccount(
    val username: String,
    val displayName: String,
    val email: String,
    val passwordHash: String?,
    val uiLang: String,
)
