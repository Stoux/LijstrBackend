package nl.lijstr.identity

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema

/** Global user permissions. Code checks these, never roles. */
@Schema(enumAsRef = true)
enum class Permission(
    @get:JsonValue val code: String,
) {
    MOVIES("movies"),
    SHOWS("shows"),
    INTEGRATIONS("integrations"),
    ADMIN("admin"),
    ;

    companion object {
        fun fromCode(code: String): Permission = entries.first { it.code == code }
    }
}
