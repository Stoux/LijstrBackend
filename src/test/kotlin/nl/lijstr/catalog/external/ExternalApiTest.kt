package nl.lijstr.catalog.external

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount.times
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound
import org.springframework.test.web.client.response.MockRestResponseCreators.withServerError
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.test.web.client.response.MockRestResponseCreators.withTooManyRequests
import java.io.IOException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalApiTest {
    private val mock = MockedApi("test", "https://api.test", ExternalApiConfiguration.plainMapper())

    data class Thing(
        val name: String,
    )

    @Test
    fun `parses json`() {
        mock.server.expect(requestTo("https://api.test/things/1")).andRespond(json("""{"name":"a"}"""))
        assertEquals(Thing("a"), mock.api.get<Thing> { it.path("/things/{id}").build(1) })
    }

    @Test
    fun `not found is null`() {
        mock.server.expect(requestTo("https://api.test/things/1")).andRespond(withResourceNotFound())
        assertNull(mock.api.get<Thing> { it.path("/things/{id}").build(1) })
    }

    @Test
    fun `429 waits Retry-After, then retries`() {
        mock.server.expect(requestTo("https://api.test/x")).andRespond(withTooManyRequests(7))
        mock.server.expect(requestTo("https://api.test/x")).andRespond(json("""{"name":"b"}"""))
        assertEquals(Thing("b"), mock.api.get<Thing> { it.path("/x").build() })
        assertEquals(listOf(Duration.ofSeconds(7)), mock.sleeps)
    }

    @Test
    fun `5xx and io errors back off exponentially, then give up`() {
        mock.server.expect(requestTo("https://api.test/x")).andRespond(withServerError())
        mock.server.expect(requestTo("https://api.test/x")).andRespond { throw IOException("reset") }
        mock.server.expect(requestTo("https://api.test/x")).andRespond(withServerError())
        val error = assertThrows<ExternalApiException> { mock.api.get<Thing> { it.path("/x").build() } }
        assertEquals(500, error.status)
        assertEquals(listOf(Duration.ofSeconds(1), Duration.ofSeconds(2)), mock.sleeps)
    }

    @Test
    fun `client errors fail at once`() {
        mock.server.expect(times(1), requestTo("https://api.test/x")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        val error = assertThrows<ExternalApiException> { mock.api.get<Thing> { it.path("/x").build() } }
        assertEquals(401, error.status)
        mock.server.verify()
    }

    @Test
    fun `posts json`() {
        mock.server
            .expect(requestTo("https://api.test/batch"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("""{"ids":[1,2]}"""))
            .andRespond(json("""[{"name":"c"}]"""))
        val result = mock.api.post<List<Thing>>(mapOf("ids" to listOf(1, 2))) { it.path("/batch").build() }
        assertEquals(listOf(Thing("c")), result)
    }

    @Test
    fun `backoff is capped`() {
        val backoff = ExternalApi.Backoff(initial = Duration.ofSeconds(10), max = Duration.ofSeconds(30))
        assertEquals(Duration.ofSeconds(20), backoff.delay(2))
        assertEquals(Duration.ofSeconds(30), backoff.delay(40))
    }

    @Test
    fun `io failure message`() {
        assertEquals("x call failed (I/O)", ExternalApiException("x", null).message)
    }

    private fun json(body: String) = withSuccess(body, MediaType.APPLICATION_JSON)
}
