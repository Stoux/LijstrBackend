package nl.lijstr.identity.reset

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import nl.lijstr.identity.Me
import nl.lijstr.identity.account.MeService
import nl.lijstr.identity.account.PasswordPolicy
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.auth.AttemptKind
import nl.lijstr.identity.auth.LoginAttempts
import nl.lijstr.identity.auth.PasswordLogins
import nl.lijstr.identity.auth.SessionLogin
import nl.lijstr.identity.mail.IdentityMails
import nl.lijstr.identity.mail.SecurityChange
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.PASSWORD_RESET
import nl.lijstr.platform.security.Tokens
import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

data class PasswordResetRequest(
    @field:NotBlank @field:Email val email: String,
)

data class PasswordResetConfirmRequest(
    @field:NotBlank val token: String,
    @field:NotBlank val newPassword: String,
)

/** Reset by e-mail: single-use token, valid 1 hour, only its SHA-256 is stored. */
@RestController
@Tag(name = "auth")
class PasswordResetController(
    private val db: DSLContext,
    private val users: UserRepository,
    private val attempts: LoginAttempts,
    private val passwordEncoder: PasswordEncoder,
    private val sessionLogin: SessionLogin,
    private val passwordLogins: PasswordLogins,
    private val meService: MeService,
    private val mails: IdentityMails,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
    @param:Qualifier("applicationTaskExecutor") private val executor: TaskExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/auth/password-reset")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(
        operationId = "requestPasswordReset",
        summary = "Mail a reset link; always 202, also for unknown addresses",
    )
    fun request(
        @Valid @RequestBody body: PasswordResetRequest,
        request: HttpServletRequest,
    ) {
        val email = body.email.trim()
        attempts.checkPasswordReset(email, request.remoteAddr)
        val user = users.findByEmail(email)?.takeIf { it.active }
        attempts.record(AttemptKind.PASSWORD_RESET, email, user?.id, request.remoteAddr, success = user != null)
        if (user == null) return
        // Off the request thread: answering as fast as for an unknown address hides who has an account.
        executor.execute {
            val token = Tokens.random()
            val now = OffsetDateTime.now(clock)
            try {
                db
                    .insertInto(PASSWORD_RESET)
                    .set(PASSWORD_RESET.USER_ID, user.id)
                    .set(PASSWORD_RESET.TOKEN_HASH, Tokens.sha256(token))
                    .set(PASSWORD_RESET.CREATED_AT, now)
                    .set(PASSWORD_RESET.EXPIRES_AT, now.plus(VALIDITY))
                    .execute()
                mails.passwordReset(user, token)
            } catch (e: DataAccessException) {
                log.error("Storing a password reset failed", e)
            }
        }
    }

    @PostMapping("/auth/password-reset/confirm")
    @Operation(operationId = "confirmPasswordReset", summary = "Set a new password with a reset token; logs you in")
    fun confirm(
        @Valid @RequestBody body: PasswordResetConfirmRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Me {
        PasswordPolicy.check(body.newPassword)
        val now = OffsetDateTime.now(clock)
        val user =
            transactions.execute {
                val reset =
                    db
                        .selectFrom(PASSWORD_RESET)
                        .where(
                            PASSWORD_RESET.TOKEN_HASH.eq(Tokens.sha256(body.token)),
                            PASSWORD_RESET.USED_AT.isNull,
                            PASSWORD_RESET.EXPIRES_AT.gt(now),
                        ).forUpdate()
                        .fetchOne() ?: throw ApiException(ErrorCode.TOKEN_INVALID)
                val user =
                    users.findById(reset.userId)?.takeIf { it.active } ?: throw ApiException(ErrorCode.TOKEN_INVALID)
                users.updatePasswordHash(user.id, passwordEncoder.encode(body.newPassword)!!)
                // Every open link for this account dies with the one used.
                db
                    .update(PASSWORD_RESET)
                    .set(PASSWORD_RESET.USED_AT, now)
                    .where(PASSWORD_RESET.USER_ID.eq(user.id), PASSWORD_RESET.USED_AT.isNull)
                    .execute()
                user
            }
        sessionLogin.endAllSessions(user.username)
        mails.securityNotice(user, SecurityChange.PASSWORD_CHANGED)
        // With two-step login on, a reset link is only the password step: the code still comes.
        // Read again: the held step is tied to the new password.
        passwordLogins.complete(users.findById(user.id) ?: user, rememberMe = false, request, response)
        return meService.me(user.id)
    }

    @Scheduled(cron = "0 27 3 * * *", zone = "Europe/Amsterdam")
    fun purgeExpired() {
        db
            .deleteFrom(
                PASSWORD_RESET,
            ).where(PASSWORD_RESET.EXPIRES_AT.lt(OffsetDateTime.now(clock).minus(Duration.ofDays(1))))
            .execute()
    }

    private companion object {
        val VALIDITY: Duration = Duration.ofHours(1)
    }
}
