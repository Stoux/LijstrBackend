package nl.lijstr.support

import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * A browser stand-in over MockMvc: keeps cookies (session, XSRF-TOKEN) between calls and echoes
 * the CSRF token in `X-XSRF-TOKEN` like Angular does.
 */
class ApiClient(
    private val mockMvc: MockMvc,
    var ip: String = "127.0.0.1",
) {
    val cookies = mutableMapOf<String, String>()

    /** Sent with every call, like a guest token. */
    val headers = mutableMapOf<String, String>()
    val json: JsonMapper = JsonMapper.builder().build()

    /** Primes the CSRF cookie, like the app shell's first ping. */
    fun init(): ApiClient = apply { get("/api/v1/ping") }

    fun get(path: String) = call(HttpMethod.GET, path)

    fun post(
        path: String,
        body: Any? = null,
        csrf: Boolean = true,
    ) = call(HttpMethod.POST, path, body, csrf)

    fun patch(
        path: String,
        body: Any?,
    ) = call(HttpMethod.PATCH, path, body)

    fun put(
        path: String,
        body: Any? = null,
    ) = call(HttpMethod.PUT, path, body)

    fun delete(path: String) = call(HttpMethod.DELETE, path)

    fun login(
        login: String,
        password: String,
        rememberMe: Boolean = false,
    ): Response {
        if ("XSRF-TOKEN" !in cookies) init()
        return post("/api/v1/auth/login", mapOf("login" to login, "password" to password, "rememberMe" to rememberMe))
    }

    fun call(
        method: HttpMethod,
        path: String,
        body: Any? = null,
        csrf: Boolean = true,
    ): Response {
        val request =
            MockMvcRequestBuilders.request(method, path).with {
                it.remoteAddr = ip
                it
            }
        cookies.forEach { (name, value) -> request.cookie(jakarta.servlet.http.Cookie(name, value)) }
        headers.forEach { (name, value) -> request.header(name, value) }
        if (csrf) cookies["XSRF-TOKEN"]?.let { request.header("X-XSRF-TOKEN", it) }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON)
            request.content(if (body is String) body else json.writeValueAsString(body))
        }
        val response = mockMvc.perform(request).andReturn().response
        remember(response)
        return Response(response, json)
    }

    /** Opens a server-sent event stream; its content grows as events arrive. */
    fun stream(path: String): MockHttpServletResponse {
        val request = MockMvcRequestBuilders.get(path).accept(MediaType.TEXT_EVENT_STREAM)
        cookies.forEach { (name, value) -> request.cookie(jakarta.servlet.http.Cookie(name, value)) }
        headers.forEach { (name, value) -> request.header(name, value) }
        return mockMvc.perform(request).andReturn().response
    }

    private fun remember(response: MockHttpServletResponse) {
        response.getHeaders("Set-Cookie").forEach { header ->
            val (name, value) = header.substringBefore(';').split('=', limit = 2)
            if (value.isEmpty() || "Max-Age=0" in header) cookies.remove(name) else cookies[name] = value
        }
    }

    class Response(
        val raw: MockHttpServletResponse,
        private val json: JsonMapper,
    ) {
        val status: Int get() = raw.status
        val body: JsonNode by lazy { json.readTree(raw.contentAsString.ifEmpty { "null" }) }

        fun errorCode(): String? = body["errorCode"]?.asString()

        fun setCookie(name: String): String? = raw.getHeaders("Set-Cookie").firstOrNull { it.startsWith("$name=") }

        override fun toString() = "$status ${raw.contentAsString}"
    }
}
