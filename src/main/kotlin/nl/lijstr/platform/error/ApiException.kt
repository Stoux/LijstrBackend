package nl.lijstr.platform.error

/** Throw from any module to answer with a ProblemDetail carrying [errorCode]. */
open class ApiException(
    val errorCode: ErrorCode,
    message: String? = null,
) : RuntimeException(message ?: errorCode.title)
