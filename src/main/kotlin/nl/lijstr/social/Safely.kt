package nl.lijstr.social

import org.slf4j.Logger
import org.springframework.dao.DataAccessException
import tools.jackson.core.JacksonException

/**
 * For after-commit listeners: the write they follow is already in, so a failure here is logged
 * (and reaches Sentry) instead of failing that request.
 */
internal fun Logger.safely(
    what: String,
    block: () -> Unit,
) {
    try {
        block()
    } catch (e: DataAccessException) {
        error("Social follow-up '{}' failed", what, e)
    } catch (e: org.jooq.exception.DataAccessException) {
        error("Social follow-up '{}' failed", what, e)
    } catch (e: JacksonException) {
        error("Social follow-up '{}' failed", what, e)
    }
}
