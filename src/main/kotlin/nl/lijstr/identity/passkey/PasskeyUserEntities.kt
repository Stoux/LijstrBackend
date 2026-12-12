package nl.lijstr.identity.passkey

import nl.lijstr.platform.db.eqCitext
import nl.lijstr.platform.jooq.Tables.APP_USER
import org.jooq.DSLContext
import org.springframework.security.web.webauthn.api.Bytes
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository
import org.springframework.stereotype.Component

/**
 * WebAuthn user entities live on `app_user`: name = username, user handle = a random
 * `webauthn_user_id` made on first use (never the database id).
 */
@Component
class PasskeyUserEntities(
    private val db: DSLContext,
) : PublicKeyCredentialUserEntityRepository {
    override fun findById(id: Bytes): PublicKeyCredentialUserEntity? =
        db
            .select(APP_USER.USERNAME, APP_USER.DISPLAY_NAME)
            .from(APP_USER)
            .where(APP_USER.WEBAUTHN_USER_ID.eq(id.bytes))
            .fetchOne { entity(id, it.value1(), it.value2()) }

    override fun findByUsername(username: String): PublicKeyCredentialUserEntity? {
        val user =
            db
                .select(APP_USER.ID, APP_USER.USERNAME, APP_USER.DISPLAY_NAME, APP_USER.WEBAUTHN_USER_ID)
                .from(APP_USER)
                .where(APP_USER.USERNAME.eqCitext(username))
                .fetchOne() ?: return null
        val handle = user.value4()?.let(::Bytes) ?: Bytes.random().also { assignHandle(user.value1(), it) }
        return entity(handle, user.value2(), user.value3())
    }

    override fun save(userEntity: PublicKeyCredentialUserEntity) {
        db
            .update(APP_USER)
            .set(APP_USER.WEBAUTHN_USER_ID, userEntity.id.bytes)
            .where(APP_USER.USERNAME.eqCitext(userEntity.name), APP_USER.WEBAUTHN_USER_ID.isNull)
            .execute()
    }

    override fun delete(id: Bytes) {
        db
            .update(APP_USER)
            .setNull(APP_USER.WEBAUTHN_USER_ID)
            .where(APP_USER.WEBAUTHN_USER_ID.eq(id.bytes))
            .execute()
    }

    /** The user id behind a WebAuthn user handle. */
    fun userIdOf(handle: Bytes): Long? =
        db
            .select(APP_USER.ID)
            .from(APP_USER)
            .where(APP_USER.WEBAUTHN_USER_ID.eq(handle.bytes))
            .fetchOne(APP_USER.ID)

    private fun assignHandle(
        userId: Long,
        handle: Bytes,
    ) {
        db
            .update(APP_USER)
            .set(APP_USER.WEBAUTHN_USER_ID, handle.bytes)
            .where(APP_USER.ID.eq(userId))
            .execute()
    }

    private fun entity(
        id: Bytes,
        username: String,
        displayName: String,
    ): PublicKeyCredentialUserEntity =
        ImmutablePublicKeyCredentialUserEntity
            .builder()
            .id(id)
            .name(username)
            .displayName(displayName)
            .build()
}
