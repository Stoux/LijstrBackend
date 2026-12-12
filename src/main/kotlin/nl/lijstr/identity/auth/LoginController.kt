package nl.lijstr.identity.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import nl.lijstr.identity.Me
import nl.lijstr.identity.account.MeService
import nl.lijstr.identity.account.PasswordPolicy
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class LoginRequest(
    @field:NotBlank val login: String,
    @field:NotBlank val password: String,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) val rememberMe: Boolean = false,
)

@RestController
@Tag(name = "auth")
class LoginController(
    private val users: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val attempts: LoginAttempts,
    private val sessionLogin: SessionLogin,
    private val meService: MeService,
) {
    @PostMapping("/auth/login")
    @Operation(operationId = "login", summary = "Log in with username or e-mail and password")
    fun login(
        @Valid @RequestBody body: LoginRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        val login = body.login.trim()
        val ip = request.remoteAddr
        val user = users.findByLogin(login)
        attempts.checkLogin(login, user?.id, ip)

        val hash = user?.passwordHash
        // Always run BCrypt, so an unknown login takes as long as a wrong password.
        val matches =
            PasswordPolicy.fitsBcrypt(body.password) && passwordEncoder.matches(body.password, hash ?: DUMMY_HASH)
        if (user == null || hash == null || !matches) {
            attempts.record(AttemptKind.LOGIN, login, user?.id, ip, success = false, reason = "bad_credentials")
            throw ApiException(ErrorCode.INVALID_CREDENTIALS)
        }
        if (!user.active) {
            attempts.record(AttemptKind.LOGIN, login, user.id, ip, success = false, reason = "deactivated")
            throw ApiException(ErrorCode.ACCOUNT_DEACTIVATED)
        }
        attempts.record(AttemptKind.LOGIN, login, user.id, ip, success = true)
        sessionLogin.logIn(user, body.rememberMe, request, response)
        return meService.me(user.id)
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "logout", summary = "End the current session")
    fun logout(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        sessionLogin.logOut(request, response)
    }

    private companion object {
        // BCrypt of a random throwaway string.
        const val DUMMY_HASH = "\$2a\$10\$LJLTy7Ez6DOM0x6RNwzJMOnS8PiyBTQakD0Ws2w2SgMdtdV6nd2A."
    }
}
