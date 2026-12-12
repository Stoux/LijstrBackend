package nl.lijstr.platform.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.lijstr.platform.error.ApiProblemDetail
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.net.URI

/** Writes security failures as ProblemDetail, since they never reach the MVC exception handler. */
@Component
class ProblemResponseWriter(
    private val jsonMapper: JsonMapper,
) : AuthenticationEntryPoint,
    AccessDeniedHandler {
    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: AuthenticationException,
    ) = write(request, response, ErrorCode.UNAUTHENTICATED)

    override fun handle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        accessDeniedException: AccessDeniedException,
    ) = write(request, response, ErrorCode.FORBIDDEN)

    fun write(
        request: HttpServletRequest,
        response: HttpServletResponse,
        errorCode: ErrorCode,
    ) {
        val problem = ApiProblemDetail(errorCode).apply { instance = URI.create(request.requestURI) }
        response.status = errorCode.status.value()
        response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        jsonMapper.writeValue(response.outputStream, problem)
    }

    /** Plain JSON success body, for responses written outside MVC (passkey login). */
    fun writeJson(
        response: HttpServletResponse,
        body: Any,
    ) {
        response.status = HttpServletResponse.SC_OK
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        jsonMapper.writeValue(response.outputStream, body)
    }
}
