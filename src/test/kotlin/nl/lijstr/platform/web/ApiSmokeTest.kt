package nl.lijstr.platform.web

import nl.lijstr.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.http.MediaType
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The contract over real HTTP: ping, Actuator on its own port, security defaults. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["management.server.port=0"],
)
@Import(TestcontainersConfiguration::class)
class ApiSmokeTest(
    @Value("\${local.server.port}") private val port: Int,
    @Value("\${local.management.port}") private val managementPort: Int,
    @Autowired private val environment: Environment,
) {
    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()

    @Test
    fun `ping answers with app, version and time`() {
        val response = get(port, "/api/v1/ping")

        assertEquals(200, response.statusCode())
        val body = json.readTree(response.body())
        assertEquals("lijstr", body["app"].asString())
        assertEquals("3.0.0-SNAPSHOT", body["version"].asString())
        assertNotNull(Instant.parse(body["time"].asString()))
    }

    @Test
    fun `ping hands out the CSRF cookie the frontend echoes back`() {
        val cookies = get(port, "/api/v1/ping").headers().allValues("Set-Cookie")

        assertTrue(cookies.any { it.startsWith("XSRF-TOKEN=") }, "cookies: $cookies")
    }

    @Test
    fun `unknown routes are denied with a ProblemDetail`() {
        val response = get(port, "/api/v1/nothing-here")

        assertEquals(401, response.statusCode())
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, response.headers().firstValue("Content-Type").get())
        val body = json.readTree(response.body())
        assertEquals("unauthenticated", body["errorCode"].asString())
        assertEquals("https://lijstr.nl/errors/unauthenticated", body["type"].asString())
        assertEquals("/api/v1/nothing-here", body["instance"].asString())
    }

    @Test
    fun `writes without a CSRF token are forbidden`() {
        val request =
            HttpRequest
                .newBuilder(URI.create("http://127.0.0.1:$port/api/v1/ping"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())

        assertEquals(403, response.statusCode())
        assertEquals("forbidden", json.readTree(response.body())["errorCode"].asString())
    }

    @Test
    fun `health is up on the management port`() {
        val response = get(managementPort, "/actuator/health")

        assertEquals(200, response.statusCode())
        assertEquals("UP", json.readTree(response.body())["status"].asString())
        assertEquals(200, get(managementPort, "/actuator/info").statusCode())
    }

    @Test
    fun `session cookie uses the contract name`() {
        assertEquals("LIJSTR_SESSION", environment.getProperty("server.servlet.session.cookie.name"))
    }

    private fun get(
        port: Int,
        path: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
}
