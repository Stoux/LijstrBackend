package nl.lijstr.platform.error

import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.net.URI
import kotlin.test.assertEquals

class ErrorCodeTest {
    @Test
    fun `codes are snake_case and their type points to the docs`() {
        ErrorCode.entries.forEach {
            assertEquals(it.name.lowercase(), it.code)
            assertEquals(URI.create("https://lijstr.nl/errors/${it.code}"), it.type)
        }
    }

    @Test
    fun `statuses Spring raises map to the generic code`() {
        assertEquals(ErrorCode.BAD_REQUEST, ErrorCode.forStatus(HttpStatus.BAD_REQUEST))
        assertEquals(ErrorCode.NOT_FOUND, ErrorCode.forStatus(HttpStatus.NOT_FOUND))
        assertEquals(ErrorCode.INTERNAL_ERROR, ErrorCode.forStatus(HttpStatus.BAD_GATEWAY))
        assertEquals(ErrorCode.BAD_REQUEST, ErrorCode.forStatus(HttpStatus.CONFLICT))
    }

    @Test
    fun `constraint names become field error codes`() {
        assertEquals("not_blank", "NotBlank".toSnakeCase())
        assertEquals("size", "Size".toSnakeCase())
        assertEquals("email", "Email".toSnakeCase())
    }
}
