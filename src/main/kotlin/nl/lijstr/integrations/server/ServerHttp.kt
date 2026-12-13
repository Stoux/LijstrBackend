package nl.lijstr.integrations.server

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/**
 * A server call that failed: unreachable, a bad key (401/403) or an error answer. Reaches the
 * client as `connection_failed` with the server's status as reason.
 */
class ServerException(
    val status: Int?,
    message: String,
    cause: Throwable? = null,
) : ApiException(ErrorCode.CONNECTION_FAILED, message, reason = status?.toString()) {
    init {
        cause?.let(::initCause)
    }
}

/**
 * JSON over HTTP to one owner's server. No retries: polls and syncs run again on schedule, and the
 * wizard wants a quick answer. [policy] vets the address before every call; redirects aren't
 * followed, so they can't lead somewhere it wouldn't allow.
 */
class ServerHttp(
    private val baseUrl: String,
    headers: Map<String, String>,
    private val policy: HostPolicy,
    timeout: Duration = DEFAULT_TIMEOUT,
) {
    private val rest =
        RestClient
            .builder()
            .baseUrl(baseUrl.trimEnd('/'))
            .requestFactory(JdkClientHttpRequestFactory(client(timeout)).apply { setReadTimeout(timeout) })
            .defaultHeaders { h ->
                headers.forEach { (k, v) -> h.set(k, v) }
                h.accept = listOf(MediaType.APPLICATION_JSON)
            }.build()

    fun get(
        path: String,
        query: Map<String, Any> = emptyMap(),
    ): JsonNode =
        call {
            rest.get().uri { b ->
                query.entries.fold(b.path(path)) { u, (k, v) -> u.queryParam(k, v) }.build()
            }
        }

    fun post(
        path: String,
        body: Any,
    ): JsonNode =
        call {
            rest
                .post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(MAPPER.writeValueAsString(body))
        }

    private fun call(spec: () -> RestClient.RequestHeadersSpec<*>): JsonNode =
        try {
            policy.check(baseUrl)
            val body =
                spec()
                    .retrieve()
                    .onStatus({ it.is3xxRedirection }) { _, response ->
                        throw ServerException(
                            response.statusCode.value(),
                            "Server redirects; enter the address it goes to",
                        )
                    }.body(String::class.java)
            if (body.isNullOrBlank()) MAPPER.createObjectNode() else MAPPER.readTree(body)
        } catch (e: RestClientResponseException) {
            throw ServerException(e.statusCode.value(), "Server answered ${describe(e.statusCode)}", e)
        } catch (e: RestClientException) {
            throw ServerException(null, "Server unreachable: ${e.message}", e)
        }

    private fun describe(status: HttpStatusCode) =
        when (status.value()) {
            UNAUTHORIZED, FORBIDDEN -> "${status.value()}, check the API key"
            else -> status.value().toString()
        }

    companion object {
        val MAPPER: ObjectMapper =
            jacksonMapperBuilder()
                .disable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                ).build()
        private val DEFAULT_TIMEOUT = Duration.ofSeconds(15)
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403

        private fun client(timeout: Duration) =
            HttpClient
                .newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()

        fun normalize(baseUrl: String): String = URI(baseUrl.trim()).toString().trimEnd('/')
    }
}

/** Text of a JSON field, null for missing, null or blank. */
fun JsonNode?.text(field: String): String? =
    this
        ?.get(field)
        ?.takeUnless { it.isNull }
        ?.asString()
        ?.takeIf { it.isNotBlank() }

fun JsonNode?.items(field: String): List<JsonNode> =
    this
        ?.get(field)
        ?.takeIf { it.isArray }
        ?.toList()
        .orEmpty()
