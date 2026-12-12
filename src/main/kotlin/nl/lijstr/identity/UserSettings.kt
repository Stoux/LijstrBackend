package nl.lijstr.identity

import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Service

/** Notification, spoiler and digest settings; the JSON belongs to the social module. */
data class SocialSettings(
    val userId: Long,
    val notifyMatrix: String?,
    val spoilerPreset: String,
    val spoilerMatrix: String?,
    val digestInterval: String,
    /** Weekly / fortnightly: ISO day of week, monthly: day of month. */
    val digestDay: Int?,
)

/** Where a mail to a person goes, in their language. */
data class MailTarget(
    val userId: Long,
    val email: String,
    val uiLang: String,
)

@Service
class UserSettings(
    private val db: DSLContext,
) {
    fun social(userIds: Collection<Long>): Map<Long, SocialSettings> =
        db
            .selectFrom(USER_SETTING)
            .where(USER_SETTING.USER_ID.`in`(userIds))
            .fetch()
            .associate {
                it.userId to
                    SocialSettings(
                        it.userId,
                        it.notifyMatrix?.data(),
                        it.spoilerPreset,
                        it.spoilerMatrix?.data(),
                        it.digestInterval,
                        it.digestDay?.toInt(),
                    )
            }

    fun social(userId: Long): SocialSettings =
        social(listOf(userId))[userId] ?: SocialSettings(userId, null, "normal", null, "fortnightly", null)

    fun saveNotifications(
        userId: Long,
        matrix: String?,
        interval: String,
        day: Int?,
    ) {
        db
            .update(USER_SETTING)
            .set(USER_SETTING.NOTIFY_MATRIX, matrix?.let(JSONB::valueOf))
            .set(USER_SETTING.DIGEST_INTERVAL, interval)
            .set(USER_SETTING.DIGEST_DAY, day?.toShort())
            .where(USER_SETTING.USER_ID.eq(userId))
            .execute()
    }

    fun saveSpoilers(
        userId: Long,
        preset: String,
        matrix: String?,
    ) {
        db
            .update(USER_SETTING)
            .set(USER_SETTING.SPOILER_PRESET, preset)
            .set(USER_SETTING.SPOILER_MATRIX, matrix?.let(JSONB::valueOf))
            .where(USER_SETTING.USER_ID.eq(userId))
            .execute()
    }

    /** Active people with a digest on. */
    fun digestReaders(): List<SocialSettings> {
        val ids =
            db
                .select(USER_SETTING.USER_ID)
                .from(USER_SETTING)
                .join(APP_USER)
                .on(APP_USER.ID.eq(USER_SETTING.USER_ID))
                .where(USER_SETTING.DIGEST_INTERVAL.ne("off"), APP_USER.DEACTIVATED_AT.isNull)
                .fetch(USER_SETTING.USER_ID)
        return social(ids).values.toList()
    }

    fun mailTarget(userId: Long): MailTarget? =
        db
            .select(APP_USER.EMAIL, APP_USER.UI_LANG)
            .from(APP_USER)
            .where(APP_USER.ID.eq(userId), APP_USER.DEACTIVATED_AT.isNull)
            .fetchOne()
            ?.let { MailTarget(userId, it.value1(), it.value2()) }
}
