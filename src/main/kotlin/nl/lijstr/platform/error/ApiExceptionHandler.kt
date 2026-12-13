package nl.lijstr.platform.error

import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSourceResolvable
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.validation.FieldError
import org.springframework.web.accept.InvalidApiVersionException
import org.springframework.web.accept.MissingApiVersionException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.net.URI

/** Turns every exception from a controller into an [ApiProblemDetail]. */
@RestControllerAdvice
class ApiExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(ApiException::class)
    fun handleApiException(
        ex: ApiException,
        request: WebRequest,
    ): ResponseEntity<ApiProblemDetail> =
        respond(
            ApiProblemDetail(ex.errorCode, ex.message, ex.fieldErrors, reason = ex.reason, redirect = ex.redirect),
            request,
        )

    // Let Spring Security's ExceptionTranslationFilter decide between 401 and 403.
    @ExceptionHandler(AccessDeniedException::class, AuthenticationException::class)
    fun rethrowSecurityException(ex: Exception): Nothing = throw ex

    // springdoc copies this response onto every operation, which puts ProblemDetail and ErrorCode in the spec.
    @ExceptionHandler(Exception::class)
    @ApiResponse(
        responseCode = "default",
        description = "Any error",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblemDetail::class)),
        ],
    )
    fun handleUnexpected(
        ex: Exception,
        request: WebRequest,
    ): ResponseEntity<ApiProblemDetail> {
        log.error("Unhandled exception", ex)
        return respond(ApiProblemDetail(ErrorCode.INTERNAL_ERROR, "Something went wrong on our side."), request)
    }

    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val problem =
            ApiProblemDetail(
                errorCode = errorCodeFor(ex, statusCode),
                detail = (body as? ProblemDetail)?.detail,
                fieldErrors = fieldErrorsOf(ex),
                status = statusCode,
            ).withInstanceOf(request)
        return super.handleExceptionInternal(ex, problem, headers, statusCode, request)
    }

    private fun errorCodeFor(
        ex: Exception,
        statusCode: HttpStatusCode,
    ): ErrorCode =
        when (ex) {
            is MethodArgumentNotValidException, is HandlerMethodValidationException -> ErrorCode.VALIDATION_FAILED
            is InvalidApiVersionException, is MissingApiVersionException -> ErrorCode.INVALID_API_VERSION
            else -> ErrorCode.forStatus(statusCode)
        }

    private fun fieldErrorsOf(ex: Exception): List<ApiFieldError>? =
        when (ex) {
            is MethodArgumentNotValidException -> {
                ex.bindingResult.allErrors.map { error ->
                    fieldError((error as? FieldError)?.field ?: error.objectName, error)
                }
            }

            is HandlerMethodValidationException -> {
                ex.parameterValidationResults.flatMap { result ->
                    val field = result.methodParameter.parameterName ?: "arg${result.methodParameter.parameterIndex}"
                    result.resolvableErrors.map { fieldError(field, it) }
                }
            }

            else -> {
                null
            }
        }

    private fun fieldError(
        field: String,
        error: MessageSourceResolvable,
    ) = ApiFieldError(
        field = field,
        code = error.codes?.lastOrNull()?.toSnakeCase() ?: "invalid",
        message = error.defaultMessage ?: "Invalid value",
    )

    private fun respond(
        problem: ApiProblemDetail,
        request: WebRequest,
    ): ResponseEntity<ApiProblemDetail> = ResponseEntity.status(problem.status).body(problem.withInstanceOf(request))

    private fun ApiProblemDetail.withInstanceOf(request: WebRequest) =
        apply {
            (request as? ServletWebRequest)?.let { instance = URI.create(it.request.requestURI) }
        }
}

/** `NotBlank` → `not_blank`, the constraint name as a stable field error code. */
internal fun String.toSnakeCase(): String = replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
