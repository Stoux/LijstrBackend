package nl.lijstr.platform.error

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail

/** RFC 9457 problem as every non-2xx `/api` response returns it. */
@Schema(name = "ProblemDetail", description = "RFC 9457 problem with a stable error code")
class ApiProblemDetail(
    @get:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val errorCode: ErrorCode,
    detail: String? = null,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @get:Schema(description = "Only present when errorCode is validation_failed")
    val fieldErrors: List<ApiFieldError>? = null,
    status: HttpStatusCode = errorCode.status,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @get:Schema(description = "Refines errorCode, e.g. invite_invalid: unknown, used, revoked, expired")
    val reason: String? = null,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @get:Schema(description = "Only present when errorCode is title_merged: the title id to go to instead")
    val redirect: Long? = null,
) : ProblemDetail(status.value()) {
    init {
        type = errorCode.type
        title = errorCode.title
        this.detail = detail
    }

    // Extra members go through the typed properties above, never through the untyped map.
    @Schema(hidden = true)
    override fun getProperties(): MutableMap<String, Any>? = super.getProperties()
}

@Schema(description = "One invalid field; message is an English fallback, translate by code")
data class ApiFieldError(
    val field: String,
    val code: String,
    val message: String,
)
