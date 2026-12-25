package nl.lijstr.identity.auth

import jakarta.servlet.http.HttpServletRequest
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Component

/**
 * An open session alone isn't enough for account and login changes (e-mail, two-step login, the
 * password itself): the current password, or for an account without one a login of the last minutes.
 */
@Component
class Reauth(
    private val passwordCheck: PasswordCheck,
    private val sessionLogin: SessionLogin,
) {
    fun require(
        user: UserAccount,
        currentPassword: String?,
        request: HttpServletRequest,
    ) {
        if (user.passwordHash != null) {
            passwordCheck.verifyCurrent(user, currentPassword, request.remoteAddr)
        } else if (!sessionLogin.recentlyAuthenticated(request)) {
            throw ApiException(ErrorCode.REAUTH_REQUIRED)
        }
    }
}
