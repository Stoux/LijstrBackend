package nl.lijstr.identity.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.identity.Me
import nl.lijstr.identity.account.MeService
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class LoginRequest(
    @field:NotBlank val login: String,
    @field:NotBlank val password: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val rememberMe: Boolean = false,
)

data class LoginCodeRequest(
    @field:NotBlank @field:Size(max = 32) val code: String,
)

@RestController
@Tag(name = "auth")
class LoginController(
    private val passwordCheck: PasswordCheck,
    private val attempts: LoginAttempts,
    private val sessionLogin: SessionLogin,
    private val passwordLogins: PasswordLogins,
    private val meService: MeService,
) {
    @PostMapping("/auth/login")
    @Operation(
        operationId = "login",
        summary = "Log in with username or e-mail and password; `totp_required` when the code comes next",
    )
    fun login(
        @Valid @RequestBody body: LoginRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        val ip = request.remoteAddr
        val user = passwordCheck.verify(body.login, body.password, ip)
        if (!user.active) {
            attempts.record(AttemptKind.LOGIN, body.login.trim(), user.id, ip, success = false, reason = "deactivated")
            throw ApiException(ErrorCode.ACCOUNT_DEACTIVATED)
        }
        attempts.record(AttemptKind.LOGIN, body.login.trim(), user.id, ip, success = true)
        passwordLogins.complete(user, body.rememberMe, request, response)
        return meService.me(user.id)
    }

    @PostMapping("/auth/login/code")
    @Operation(
        operationId = "loginCode",
        summary = "The second step after `totp_required`: a code from the app or a recovery code",
    )
    fun code(
        @Valid @RequestBody body: LoginCodeRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me = meService.me(passwordLogins.finish(body.code, request, response).id)

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "logout", summary = "End the current session")
    fun logout(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        sessionLogin.logOut(request, response)
    }
}
