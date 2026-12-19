package nl.lijstr.identity.account

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Me
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

data class ConfirmEmailRequest(
    @field:NotBlank val token: String,
)

data class ConfirmedEmail(
    val email: String,
)

@RestController
@Tag(name = "me")
class EmailChangeController(
    private val changes: EmailChanges,
    private val currentUsers: CurrentUsers,
    private val meService: MeService,
) {
    /** Public: the link may open on a device that isn't logged in. It doesn't log you in. */
    @PostMapping("/auth/email-change/confirm")
    @Operation(
        operationId = "confirmEmailChange",
        summary = "Make the new e-mail address the account's, with the mailed token",
    )
    fun confirm(
        @Valid @RequestBody body: ConfirmEmailRequest,
    ): ConfirmedEmail = ConfirmedEmail(changes.confirm(body.token))

    @DeleteMapping("/me/email-change")
    @Operation(operationId = "cancelEmailChange", summary = "Drop the address waiting for confirmation")
    fun cancel(): Me {
        val userId = currentUsers.require().id
        changes.cancel(userId)
        return meService.me(userId)
    }
}
