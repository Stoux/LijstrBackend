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

    /** A duplicate merged into another title; `redirect` is the one that lives on. */
    TITLE_MERGED("title_merged", HttpStatus.GONE, "Title merged"),
    METHOD_NOT_ALLOWED("method_not_allowed", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
    CONFLICT("conflict", HttpStatus.CONFLICT, "Conflict"),
    NOT_ACCEPTABLE("not_acceptable", HttpStatus.NOT_ACCEPTABLE, "Not acceptable"),
    PAYLOAD_TOO_LARGE("payload_too_large", HttpStatus.CONTENT_TOO_LARGE, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported_media_type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    INTERNAL_ERROR("internal_error", HttpStatus.INTERNAL_SERVER_ERROR, "Internal error"),
    SERVICE_UNAVAILABLE("service_unavailable", HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable"),

    // Auth and account flows. 400 rather than 401/403 so the frontend's global 401/403 handling
    // (session expired, forbidden page) doesn't kick in on a login form.
    INVALID_CREDENTIALS("invalid_credentials", HttpStatus.BAD_REQUEST, "Invalid login or password"),
    ACCOUNT_DEACTIVATED("account_deactivated", HttpStatus.BAD_REQUEST, "Account deactivated"),
    RATE_LIMITED("rate_limited", HttpStatus.TOO_MANY_REQUESTS, "Too many attempts"),
    WEAK_PASSWORD("weak_password", HttpStatus.BAD_REQUEST, "Password too weak"),
    USERNAME_TAKEN("username_taken", HttpStatus.CONFLICT, "Username taken"),
    EMAIL_TAKEN("email_taken", HttpStatus.CONFLICT, "E-mail address taken"),
    TOKEN_INVALID("token_invalid", HttpStatus.BAD_REQUEST, "Link invalid or expired"),
    INVITE_INVALID("invite_invalid", HttpStatus.BAD_REQUEST, "Invite invalid"),

    // Changing the e-mail of a passkey-only account needs a login of the last 10 minutes.
    REAUTH_REQUIRED("reauth_required", HttpStatus.FORBIDDEN, "Log in again first"),

    // Two-step login: the password was right, now the code from the app (or a recovery code).
    TOTP_REQUIRED("totp_required", HttpStatus.BAD_REQUEST, "Code from your app needed"),
    TOTP_INVALID("totp_invalid", HttpStatus.BAD_REQUEST, "Wrong or used code"),

    // The password step is too long ago (or changed since): start the login again.
    LOGIN_EXPIRED("login_expired", HttpStatus.BAD_REQUEST, "Log in again"),

    // Removing your password needs a passkey to log in with.
    PASSKEY_REQUIRED("passkey_required", HttpStatus.BAD_REQUEST, "Add a passkey first"),

    // Integrations: the server didn't answer or refused the key; the user isn't linked on Seerr.
    CONNECTION_FAILED("connection_failed", HttpStatus.BAD_REQUEST, "Server connection failed"),
    NOT_MAPPED("not_mapped", HttpStatus.BAD_REQUEST, "No linked server account"),

    // Filmavond: the night already has the most guests it takes.
    MOVIE_NIGHT_FULL("movie_night_full", HttpStatus.CONFLICT, "Movie night is full"),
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
