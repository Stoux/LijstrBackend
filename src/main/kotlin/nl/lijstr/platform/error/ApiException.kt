package nl.lijstr.platform.error

/**
 * Throw from any module to answer with a ProblemDetail carrying [errorCode]. [reason] refines a
 * code for the frontend (e.g. `invite_invalid` + `expired`).
 */
open class ApiException(
    val errorCode: ErrorCode,
    message: String? = null,
    val reason: String? = null,
    /** `title_merged`: the id to go to instead. */
    val redirect: Long? = null,
) : RuntimeException(message ?: errorCode.title)
