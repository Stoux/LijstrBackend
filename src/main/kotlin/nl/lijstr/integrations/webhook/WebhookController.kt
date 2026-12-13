package nl.lijstr.integrations.webhook

import io.swagger.v3.oas.annotations.Hidden
import jakarta.servlet.http.HttpServletRequest
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * `POST /api/v1/webhooks/{token}` from Jellyfin's webhook plugin (JSON) or Plex (multipart with a
 * `payload` part). The token in the URL is the credential; no session, no CSRF.
 */
@RestController
@Hidden
class WebhookController(
    private val webhooks: WebhookService,
) {
    @PostMapping("/webhooks/{token}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun receive(
        @PathVariable token: String,
        request: HttpServletRequest,
    ) {
        // The token first: an unknown one never gets its body read.
        val connection = webhooks.connection(token) ?: throw ApiException(ErrorCode.NOT_FOUND)
        webhooks.receive(connection, payload(request))
    }

    /** Plex's multipart (with a thumbnail) is held to the app's 4 MB request limit, JSON to [MAX_JSON]. */
    private fun payload(request: HttpServletRequest): String {
        if (request.contentType?.startsWith("multipart/") == true) return request.getParameter("payload").orEmpty()
        if (request.contentLengthLong > MAX_JSON) throw ApiException(ErrorCode.PAYLOAD_TOO_LARGE)
        val bytes = request.inputStream.readNBytes(MAX_JSON + 1)
        if (bytes.size > MAX_JSON) throw ApiException(ErrorCode.PAYLOAD_TOO_LARGE)
        return bytes.decodeToString()
    }

    private companion object {
        const val MAX_JSON = 1024 * 1024
    }
}
