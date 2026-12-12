package nl.lijstr.platform.error

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import java.net.URI

/**
 * Stable, machine-readable error codes. The frontend translates by [code], so never rename one;
 * add a new entry instead.
 */
@Schema(description = "Stable error code, the frontend translates by it", enumAsRef = true)
enum class ErrorCode(
    @get:JsonValue val code: String,
    val status: HttpStatus,
    val title: String,
) {
    BAD_REQUEST("bad_request", HttpStatus.BAD_REQUEST, "Bad request"),
    VALIDATION_FAILED("validation_failed", HttpStatus.BAD_REQUEST, "Validation failed"),
    INVALID_API_VERSION("invalid_api_version", HttpStatus.BAD_REQUEST, "Unsupported API version"),
    UNAUTHENTICATED("unauthenticated", HttpStatus.UNAUTHORIZED, "Not logged in"),
    FORBIDDEN("forbidden", HttpStatus.FORBIDDEN, "Forbidden"),
    NOT_FOUND("not_found", HttpStatus.NOT_FOUND, "Not found"),
    METHOD_NOT_ALLOWED("method_not_allowed", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
    NOT_ACCEPTABLE("not_acceptable", HttpStatus.NOT_ACCEPTABLE, "Not acceptable"),
    PAYLOAD_TOO_LARGE("payload_too_large", HttpStatus.CONTENT_TOO_LARGE, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported_media_type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    INTERNAL_ERROR("internal_error", HttpStatus.INTERNAL_SERVER_ERROR, "Internal error"),
    SERVICE_UNAVAILABLE("service_unavailable", HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable"),
    ;

    val type: URI get() = URI.create("$TYPE_BASE$code")

    companion object {
        const val TYPE_BASE = "https://lijstr.nl/errors/"

        /** Fallback for errors Spring raises itself, which only carry a status. */
        fun forStatus(status: HttpStatusCode): ErrorCode =
            when (HttpStatus.resolve(status.value())) {
                HttpStatus.UNAUTHORIZED -> UNAUTHENTICATED
                HttpStatus.FORBIDDEN -> FORBIDDEN
                HttpStatus.NOT_FOUND -> NOT_FOUND
                HttpStatus.METHOD_NOT_ALLOWED -> METHOD_NOT_ALLOWED
                HttpStatus.NOT_ACCEPTABLE -> NOT_ACCEPTABLE
                HttpStatus.CONTENT_TOO_LARGE -> PAYLOAD_TOO_LARGE
                HttpStatus.UNSUPPORTED_MEDIA_TYPE -> UNSUPPORTED_MEDIA_TYPE
                HttpStatus.SERVICE_UNAVAILABLE -> SERVICE_UNAVAILABLE
                else -> if (status.is5xxServerError) INTERNAL_ERROR else BAD_REQUEST
            }
    }
}
