package nl.lijstr.identity.passkey

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.identity.account.MeService
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.auth.AttemptKind
import nl.lijstr.identity.auth.LoginAttempts
import nl.lijstr.identity.auth.SessionLogin
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.ProblemResponseWriter
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime

/**
 * Finishes `POST /auth/webauthn/login`: answers with `Me` like the password login does.
 * `?rememberMe=true` turns the session into a remember-me session.
 */
@Component
class PasskeyLoginHandler(
    private val users: UserRepository,
    private val attempts: LoginAttempts,
    private val sessionLogin: SessionLogin,
    private val meService: MeService,
    private val problems: ProblemResponseWriter,
    private val clock: Clock,
) : AuthenticationSuccessHandler,
    AuthenticationFailureHandler {
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val user = users.findByUsername(authentication.name)
        if (user == null || !user.active) {
            attempts.record(
                AttemptKind.LOGIN,
                authentication.name,
                user?.id,
                request.remoteAddr,
                success = false,
                reason = "deactivated",
            )
            sessionLogin.logOut(request, response)
            problems.write(request, response, ErrorCode.ACCOUNT_DEACTIVATED)
            return
        }
        attempts.record(
            AttemptKind.LOGIN,
            user.username,
            user.id,
            request.remoteAddr,
            success = true,
            reason = "passkey",
        )
        if (request.getParameter("rememberMe").toBoolean()) sessionLogin.rememberMe(request)
        sessionLogin.markAuthenticated(request)
        sessionLogin.rotateCsrfToken(request, response)
        users.touchLastSeen(user.id, OffsetDateTime.now(clock))
        problems.writeJson(response, meService.me(user.id))
    }

    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) {
        attempts.record(AttemptKind.LOGIN, null, null, request.remoteAddr, success = false, reason = "passkey_failed")
        problems.write(request, response, ErrorCode.INVALID_CREDENTIALS)
    }
}
