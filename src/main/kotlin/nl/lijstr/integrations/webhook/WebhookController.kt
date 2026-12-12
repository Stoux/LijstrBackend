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
        val multipart = request.contentType?.startsWith("multipart/") == true
        val payload =
            if (multipart) {
                request
                    .getParameter(
                        "payload",
                    ).orEmpty()
            } else {
                request.inputStream.readAllBytes().decodeToString()
            }
        if (!webhooks.receive(token, payload)) throw ApiException(ErrorCode.NOT_FOUND)
    }
}
