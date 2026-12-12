package nl.lijstr.identity.passkey

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.PASSKEY
import org.jooq.DSLContext
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

data class Passkey(
    val id: Long,
    val name: String,
    val createdAt: OffsetDateTime,
    val lastUsedAt: OffsetDateTime?,
)

data class RenamePasskeyRequest(
    @field:NotBlank @field:Size(max = 60) val name: String,
)

/** Managing your own passkeys; registering one goes through the WebAuthn ceremony endpoints. */
@RestController
@Tag(name = "me")
class PasskeyController(
    private val currentUsers: CurrentUsers,
    private val users: UserRepository,
    private val db: DSLContext,
) {
    @GetMapping("/me/passkeys")
    @Operation(operationId = "listPasskeys")
    fun list(): List<Passkey> =
        db
            .selectFrom(PASSKEY)
            .where(PASSKEY.USER_ID.eq(currentUsers.require().id))
            .orderBy(PASSKEY.CREATED_AT)
            .fetch { Passkey(it.id, it.name, it.createdAt, it.lastUsedAt) }

    @PatchMapping("/me/passkeys/{id}")
    @Operation(operationId = "renamePasskey")
    fun rename(
        @PathVariable id: Long,
        @Valid @RequestBody body: RenamePasskeyRequest,
    ): Passkey {
        val record = own(id)
        record.name = body.name.trim()
        record.store()
        return Passkey(record.id, record.name, record.createdAt, record.lastUsedAt)
    }

    @DeleteMapping("/me/passkeys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    @Operation(operationId = "deletePasskey", summary = "Remove a passkey; refused when it's your only way to log in")
    fun delete(
        @PathVariable id: Long,
    ) {
        val record = own(id)
        val user = users.findById(record.userId) ?: throw ApiException(ErrorCode.UNAUTHENTICATED)
        if (user.passwordHash == null && users.passkeyCount(user.id) <= 1) {
            throw ApiException(
                ErrorCode.BAD_REQUEST,
                "Set a password before removing your last passkey",
                "last_login_method",
            )
        }
        record.delete()
    }

    private fun own(id: Long) =
        db.selectFrom(PASSKEY).where(PASSKEY.ID.eq(id), PASSKEY.USER_ID.eq(currentUsers.require().id)).fetchOne()
            ?: throw ApiException(ErrorCode.NOT_FOUND)
}
