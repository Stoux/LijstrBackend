package nl.lijstr.catalog.external

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriBuilder
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.time.Duration

/**
 * JSON over HTTP for one external API: rate limited, 404 as null, and retries with backoff on
 * 429 (honouring `Retry-After`, for every caller of the limiter), 5xx and I/O errors.
 */
class ExternalApi(
    val name: String,
    private val rest: RestClient,
    @PublishedApi internal val mapper: ObjectMapper,
    private val limiter: RateLimiter,
    private val backoff: Backoff = Backoff(),
    private val sleep: (Duration) -> Unit = Thread::sleep,
) {
    class Response(
        val status: Int,
        val headers: HttpHeaders,
        val body: ByteArray,
    )

    data class Backoff(
        val maxAttempts: Int = 5,
        val initial: Duration = Duration.ofSeconds(1),
        val max: Duration = Duration.ofMinutes(1),
    ) {
        fun delay(attempt: Int): Duration {
            val factor = 1L shl (attempt - 1).coerceAtMost(MAX_SHIFT)
            return minOf(initial.multipliedBy(factor), max)
        }

        private companion object {
            const val MAX_SHIFT = 20
        }
    }

    inline fun <reified T : Any> get(noinline uri: (UriBuilder) -> URI): T? =
        send(HttpMethod.GET, uri)?.let { mapper.readValue(it.body, object : TypeReference<T>() {}) }

    inline fun <reified T : Any> post(
        body: Any,
        noinline uri: (UriBuilder) -> URI,
    ): T? = send(HttpMethod.POST, uri, body)?.let { mapper.readValue(it.body, object : TypeReference<T>() {}) }

    /** Raw call; null on 404, throws [ExternalApiException] once retries run out. */
    fun send(
        method: HttpMethod,
        uri: (UriBuilder) -> URI,
        body: Any? = null,
    ): Response? {
        var attempt = 1
        while (true) {
            limiter.acquire()
            // Null means an I/O failure.
            val response = attempt(method, uri, body)
            val status = response?.status
            when {
                status == HttpStatus.NOT_FOUND.value() -> return null
                status in SUCCESS -> return response
                status != null && !retryable(status) -> throw ExternalApiException(name, status)
                attempt >= backoff.maxAttempts -> throw ExternalApiException(name, status)
            }
            val wait = retryAfter(response) ?: backoff.delay(attempt)
            if (status == HttpStatus.TOO_MANY_REQUESTS.value()) limiter.pause(wait) else sleep(wait)
            attempt++
        }
    }

    private fun attempt(
        method: HttpMethod,
        uri: (UriBuilder) -> URI,
        body: Any?,
    ): Response? =
        try {
            val spec = rest.method(method).uri(uri)
            if (body != null) {
                spec.header(HttpHeaders.CONTENT_TYPE, "application/json").body(mapper.writeValueAsBytes(body))
            }
            spec.exchange { _, response ->
                Response(response.statusCode.value(), response.headers, response.body.readAllBytes())
            }
        } catch (_: ResourceAccessException) {
            null
        }

    private fun retryable(status: Int) = status == HttpStatus.TOO_MANY_REQUESTS.value() || status >= SERVER_ERROR

    private fun retryAfter(response: Response?): Duration? =
        response
            ?.headers
            ?.getFirst(HttpHeaders.RETRY_AFTER)
            ?.trim()
            ?.toLongOrNull()
            ?.let { Duration.ofSeconds(it).coerceAtMost(backoff.max) }

    private companion object {
        val SUCCESS = 200..299
        const val SERVER_ERROR = 500
    }
}

class ExternalApiException(
    val api: String,
    val status: Int?,
) : RuntimeException("$api call failed" + (status?.let { " with HTTP $it" } ?: " (I/O)"))
