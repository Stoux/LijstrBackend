package nl.lijstr.groups.invite

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.INVITE
import nl.lijstr.platform.jooq.tables.records.InviteRecord
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

@Schema(enumAsRef = true)
enum class InviteStatus(
    @get:JsonValue val code: String,
) {
    PENDING("pending"),
    USED("used"),
    REVOKED("revoked"),
    EXPIRED("expired"),
}

data class InviteRow(
    val id: Long,
    val token: String,
    val groupId: Long?,
    val email: String?,
    val forExistingUser: Boolean,
    val createdBy: Long,
    val createdAt: OffsetDateTime,
    val expiresAt: OffsetDateTime,
    val usedBy: Long?,
    val usedAt: OffsetDateTime?,
    val revokedAt: OffsetDateTime?,
    /** Granted to the account the link makes. */
    val permissions: Set<Permission>,
) {
    fun status(now: OffsetDateTime): InviteStatus =
        when {
            usedAt != null -> InviteStatus.USED
            revokedAt != null -> InviteStatus.REVOKED
            !expiresAt.isAfter(now) -> InviteStatus.EXPIRED
            else -> InviteStatus.PENDING
        }
}

@Repository
class InviteRepository(
    private val db: DSLContext,
) {
    fun findById(id: Long): InviteRow? =
        db
            .selectFrom(INVITE)
            .where(INVITE.ID.eq(id))
            .fetchOne()
            ?.toRow()

    fun findByToken(token: String): InviteRow? =
        db
            .selectFrom(INVITE)
            .where(INVITE.TOKEN.eq(token))
            .fetchOne()
            ?.toRow()

    fun findAll(): List<InviteRow> = db.selectFrom(INVITE).orderBy(INVITE.CREATED_AT.desc()).fetch { it.toRow() }

    fun insert(
        token: String,
        groupId: Long?,
        email: String?,
        forExistingUser: Boolean,
        createdBy: Long,
        createdAt: OffsetDateTime,
        expiresAt: OffsetDateTime,
        permissions: Set<Permission>,
    ): Long =
        db
            .insertInto(INVITE)
            .set(INVITE.PERMISSIONS, permissions.map { it.code }.toTypedArray())
            .set(INVITE.TOKEN, token)
            .set(INVITE.GROUP_ID, groupId)
            .set(INVITE.EMAIL, email)
            .set(INVITE.FOR_EXISTING_USER, forExistingUser)
            .set(INVITE.CREATED_BY, createdBy)
            .set(INVITE.CREATED_AT, createdAt)
            .set(INVITE.EXPIRES_AT, expiresAt)
            .returning(INVITE.ID)
            .fetchOne()!!
            .id

    /** Marks the invite used, but only if it's still pending; false when someone else got there first. */
    fun claim(
        id: Long,
        userId: Long,
        now: OffsetDateTime,
    ): Boolean =
        db
            .update(INVITE)
            .set(INVITE.USED_BY, userId)
            .set(INVITE.USED_AT, now)
            .where(INVITE.ID.eq(id), INVITE.USED_AT.isNull, INVITE.REVOKED_AT.isNull, INVITE.EXPIRES_AT.gt(now))
            .execute() == 1

    fun revoke(
        id: Long,
        now: OffsetDateTime,
    ) {
        db
            .update(INVITE)
            .set(INVITE.REVOKED_AT, now)
            .where(INVITE.ID.eq(id), INVITE.USED_AT.isNull)
            .execute()
    }

    fun extend(
        id: Long,
        expiresAt: OffsetDateTime,
    ) {
        db
            .update(INVITE)
            .set(INVITE.EXPIRES_AT, expiresAt)
            .where(INVITE.ID.eq(id))
            .execute()
    }

    private fun InviteRecord.toRow() =
        InviteRow(
            id,
            token,
            groupId,
            email,
            forExistingUser,
            createdBy,
            createdAt,
            expiresAt,
            usedBy,
            usedAt,
            revokedAt,
            permissions.map(Permission::fromCode).toSet(),
        )
}
