package nl.lijstr.platform.security

import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals

class ProblemResponseWriterTest {
    private val json = JsonMapper.builder().build()
    private val writer = ProblemResponseWriter(json)
    private val request = mockk<HttpServletRequest> { every { requestURI } returns "/api/v1/groups" }

    @Test
    fun `unauthenticated requests get a 401 problem`() {
        val response = MockHttpServletResponse()

        writer.commence(request, response, InsufficientAuthenticationException("no session"))

        assertEquals(401, response.status)
        assertEquals("application/problem+json", response.contentType)
        val body = json.readTree(response.contentAsString)
        assertEquals("unauthenticated", body["errorCode"].asString())
        assertEquals("/api/v1/groups", body["instance"].asString())
    }

    @Test
    fun `denied requests get a 403 problem`() {
        val response = MockHttpServletResponse()

        writer.handle(request, response, AccessDeniedException("nope"))

        assertEquals(403, response.status)
        assertEquals("forbidden", json.readTree(response.contentAsString)["errorCode"].asString())
    }
}
