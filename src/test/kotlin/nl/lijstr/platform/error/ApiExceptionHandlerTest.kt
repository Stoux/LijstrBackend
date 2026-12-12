package nl.lijstr.platform.error

import jakarta.servlet.ServletException
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertIs

@WebMvcTest(controllers = [ErrorTestController::class])
@AutoConfigureMockMvc(addFilters = false)
@Import(ErrorTestController::class)
class ApiExceptionHandlerTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `unhandled exceptions become internal_error`() {
        mockMvc.get("/api/v1/test/boom").andExpect {
            status { isInternalServerError() }
            content { contentType(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.errorCode") { value("internal_error") }
            jsonPath("$.type") { value("https://lijstr.nl/errors/internal_error") }
            jsonPath("$.status") { value(500) }
            jsonPath("$.instance") { value("/api/v1/test/boom") }
            // Never leak the exception message.
            jsonPath("$.detail") { value("Something went wrong on our side.") }
            jsonPath("$.fieldErrors") { doesNotExist() }
        }
    }

    @Test
    fun `validation errors list the fields`() {
        mockMvc
            .post("/api/v1/test/validate") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"username": "ab", "displayName": " "}"""
            }.andExpect {
                status { isBadRequest() }
                content { contentType(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.errorCode") { value("validation_failed") }
                jsonPath("$.type") { value("https://lijstr.nl/errors/validation_failed") }
                jsonPath("$.fieldErrors[?(@.field == 'username')].code") { value("size") }
                jsonPath("$.fieldErrors[?(@.field == 'displayName')].code") { value("not_blank") }
                jsonPath("$.fieldErrors[0].message") { isNotEmpty() }
            }
    }

    @Test
    fun `api exceptions keep their code`() {
        mockMvc.get("/api/v1/test/missing-title").andExpect {
            status { isNotFound() }
            jsonPath("$.errorCode") { value("not_found") }
            jsonPath("$.detail") { value("No such title") }
        }
    }

    @Test
    fun `spring errors map by status`() {
        mockMvc.get("/api/v1/test/nope").andExpect {
            status { isNotFound() }
            content { contentType(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.errorCode") { value("not_found") }
        }
        mockMvc.post("/api/v1/test/boom").andExpect {
            status { isMethodNotAllowed() }
            jsonPath("$.errorCode") { value("method_not_allowed") }
        }
        mockMvc
            .post("/api/v1/test/validate") {
                contentType = MediaType.APPLICATION_JSON
                content = "{"
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.errorCode") { value("bad_request") }
            }
    }

    @Test
    fun `unsupported api versions are rejected`() {
        mockMvc.get("/api/v2/test/boom").andExpect {
            status { isBadRequest() }
            jsonPath("$.errorCode") { value("invalid_api_version") }
        }
    }

    @Test
    fun `security exceptions are left to the security filter`() {
        val thrown = assertThrows<ServletException> { mockMvc.get("/api/v1/test/denied") }
        assertIs<AccessDeniedException>(thrown.cause)
    }
}

// @TestComponent keeps it out of component scanning, so it never shows up in other contexts or the spec.
@TestComponent
@RestController
class ErrorTestController {
    @GetMapping("/test/boom")
    fun boom(): String = error("secret internals")

    @PostMapping("/test/validate")
    fun validate(
        @Valid @RequestBody body: ValidatedBody,
    ) = body

    @GetMapping("/test/missing-title")
    fun missingTitle(): String = throw ApiException(ErrorCode.NOT_FOUND, "No such title")

    @GetMapping("/test/denied")
    fun denied(): String = throw AccessDeniedException("no")
}

data class ValidatedBody(
    @field:Size(min = 3) val username: String,
    @field:NotBlank val displayName: String,
)
