package nl.lijstr.identity.auth

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.Tokens
import org.springframework.http.ResponseEntity
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.HexFormat

/** One logged-in browser. [id] is a handle, never the session id itself (that's the cookie). */
data class SessionInfo(
    val id: String,
    val current: Boolean,
    val createdAt: Instant,
    val lastSeenAt: Instant,
    /** The browser's user agent at login; null for sessions from before this was kept. */
    val device: String?,
    val rememberMe: Boolean,
)

/** Settings › Account: where you're logged in, and logging one of them out. */
@RestController
@Tag(name = "me")
class SessionController(
    private val sessions: FindByIndexNameSessionRepository<*>,
    private val currentUsers: CurrentUsers,
    private val sessionLogin: SessionLogin,
) {
    @GetMapping("/me/sessions")
    @Operation(operationId = "mySessions", summary = "Where you're logged in, this browser first, then most recent")
    fun list(request: HttpServletRequest): List<SessionInfo> {
        val current = request.getSession(false)?.id
        return mine()
            .map { (id, session) ->
                SessionInfo(
                    handle(id),
                    id == current,
                    session.creationTime,
                    session.lastAccessedTime,
                    session.getAttribute<String>(SessionLogin.DEVICE_ATTRIBUTE),
                    session.maxInactiveInterval >= SessionLogin.REMEMBER_ME,
                )
            }.sortedWith(compareByDescending<SessionInfo> { it.current }.thenByDescending { it.lastSeenAt })
    }

    @DeleteMapping("/me/sessions/{id}")
    @Operation(operationId = "endSession", summary = "Log that browser out (this one too, if you pick it)")
    fun end(
        @PathVariable id: String,
    ): ResponseEntity<Unit> {
        val session = mine().keys.firstOrNull { handle(it) == id } ?: throw ApiException(ErrorCode.NOT_FOUND)
        sessionLogin.endSession(currentUsers.require().username, session)
        return ResponseEntity.noContent().build()
    }

    private fun mine(): Map<String, Session> = sessions.findByPrincipalName(currentUsers.require().username)

    private fun handle(sessionId: String) = HexFormat.of().formatHex(Tokens.sha256(sessionId)).take(HANDLE)

    private companion object {
        const val HANDLE = 16
    }
}
