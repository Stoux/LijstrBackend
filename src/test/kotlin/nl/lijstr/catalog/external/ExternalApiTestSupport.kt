package nl.lijstr.catalog.external

import org.springframework.test.web.client.MockRestServiceServer
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.time.Duration

/** Recorded responses live under `src/test/resources/catalog`. */
fun fixture(path: String): String =
    requireNotNull(ExternalApi::class.java.getResource("/catalog/$path")) { "missing fixture $path" }.readText()

class MockedApi(
    name: String,
    baseUrl: String,
    mapper: ObjectMapper,
    backoff: ExternalApi.Backoff = ExternalApi.Backoff(maxAttempts = 3),
) {
    val sleeps = mutableListOf<Duration>()
    private var nanos = 0L
    private val builder = ExternalApiConfiguration.restClientBuilder(URI(baseUrl))
    val server: MockRestServiceServer = MockRestServiceServer.bindTo(builder).build()
    val api = ExternalApi(name, builder.build(), mapper, RateLimiter(UNLIMITED, { nanos }, ::sleep), backoff, ::sleep)

    private fun sleep(duration: Duration) {
        sleeps += duration
        nanos += duration.toNanos()
    }

    private companion object {
        // Slot interval rounds to zero, so only pauses and backoff show up as sleeps.
        const val UNLIMITED = 1e12
    }
}
