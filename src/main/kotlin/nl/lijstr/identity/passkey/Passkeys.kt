package nl.lijstr.identity.passkey

import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.PASSKEY
import nl.lijstr.platform.jooq.tables.records.PasskeyRecord
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.web.webauthn.api.AuthenticatorTransport
import org.springframework.security.web.webauthn.api.Bytes
import org.springframework.security.web.webauthn.api.CredentialRecord
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCose
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType
import org.springframework.security.web.webauthn.management.UserCredentialRepository
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Published when someone registers a new passkey; the security mail hangs off it. */
data class PasskeyAdded(
    val userId: Long,
    val name: String,
)

/** Spring Security's credential store on the `passkey` table. */
@Component
class Passkeys(
    private val db: DSLContext,
    private val userEntities: PasskeyUserEntities,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) : UserCredentialRepository {
    override fun save(credentialRecord: CredentialRecord) {
        val existing =
            db
                .selectFrom(
                    PASSKEY,
                ).where(PASSKEY.CREDENTIAL_ID.eq(credentialRecord.credentialId.bytes))
                .fetchOne()
        if (existing != null) {
            // Called after every passkey login with the new signature count.
            existing.signCount = credentialRecord.signatureCount
            existing.uvInitialized = credentialRecord.isUvInitialized
            existing.backupState = credentialRecord.isBackupState
            existing.lastUsedAt = credentialRecord.lastUsed.atOffset(ZoneOffset.UTC)
            existing.store()
            return
        }
        val userId =
            userEntities.userIdOf(credentialRecord.userEntityUserId) ?: error("Passkey for an unknown user handle")
        val name = credentialRecord.label.takeIf { it.isNotBlank() }?.take(MAX_NAME) ?: DEFAULT_NAME
        db
            .insertInto(PASSKEY)
            .set(PASSKEY.USER_ID, userId)
            .set(PASSKEY.CREDENTIAL_ID, credentialRecord.credentialId.bytes)
            .set(PASSKEY.PUBLIC_KEY, credentialRecord.publicKey.bytes)
            .set(PASSKEY.SIGN_COUNT, credentialRecord.signatureCount)
            .set(
                PASSKEY.TRANSPORTS,
                credentialRecord.transports
                    .orEmpty()
                    .map { it.value }
                    .toTypedArray(),
            ).set(
                PASSKEY.CREDENTIAL_TYPE,
                (credentialRecord.credentialType ?: PublicKeyCredentialType.PUBLIC_KEY)
                    .value,
            ).set(PASSKEY.UV_INITIALIZED, credentialRecord.isUvInitialized)
            .set(PASSKEY.BACKUP_ELIGIBLE, credentialRecord.isBackupEligible)
            .set(PASSKEY.BACKUP_STATE, credentialRecord.isBackupState)
            .set(PASSKEY.ATTESTATION_OBJECT, credentialRecord.attestationObject?.bytes)
            .set(PASSKEY.ATTESTATION_CLIENT_DATA_JSON, credentialRecord.attestationClientDataJSON?.bytes)
            .set(PASSKEY.NAME, name)
            .set(PASSKEY.CREATED_AT, OffsetDateTime.now(clock))
            .execute()
        events.publishEvent(PasskeyAdded(userId, name))
    }

    override fun findByCredentialId(credentialId: Bytes): CredentialRecord? =
        db
            .select(PASSKEY.asterisk(), APP_USER.WEBAUTHN_USER_ID)
            .from(PASSKEY)
            .join(APP_USER)
            .on(APP_USER.ID.eq(PASSKEY.USER_ID))
            .where(PASSKEY.CREDENTIAL_ID.eq(credentialId.bytes))
            .fetchOne { it.into(PASSKEY).toRecord(Bytes(it.get(APP_USER.WEBAUTHN_USER_ID))) }

    override fun findByUserId(userId: Bytes): List<CredentialRecord> =
        db
            .select(PASSKEY.asterisk())
            .from(PASSKEY)
            .join(APP_USER)
            .on(APP_USER.ID.eq(PASSKEY.USER_ID))
            .where(APP_USER.WEBAUTHN_USER_ID.eq(userId.bytes))
            .fetch { it.into(PASSKEY).toRecord(userId) }

    override fun delete(credentialId: Bytes) {
        db.deleteFrom(PASSKEY).where(PASSKEY.CREDENTIAL_ID.eq(credentialId.bytes)).execute()
    }

    private fun PasskeyRecord.toRecord(userHandle: Bytes): CredentialRecord =
        ImmutableCredentialRecord
            .builder()
            .credentialType(PublicKeyCredentialType.valueOf(credentialType))
            .credentialId(Bytes(credentialId))
            .userEntityUserId(userHandle)
            .publicKey(ImmutablePublicKeyCose(publicKey))
            .signatureCount(signCount)
            .uvInitialized(uvInitialized)
            .backupEligible(backupEligible)
            .backupState(backupState)
            .transports(transports.map(AuthenticatorTransport::valueOf).toSet())
            .attestationObject(attestationObject?.let(::Bytes))
            .attestationClientDataJSON(attestationClientDataJson?.let(::Bytes))
            .label(name)
            .created(createdAt.toInstant())
            .lastUsed((lastUsedAt ?: createdAt).toInstant())
            .build()

    private companion object {
        const val DEFAULT_NAME = "Passkey"
        const val MAX_NAME = 60
    }
}
