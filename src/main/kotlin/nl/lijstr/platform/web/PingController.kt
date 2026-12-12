package nl.lijstr.platform.web

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.boot.info.BuildProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@RestController
@Tag(name = "ping")
class PingController(
    private val buildProperties: BuildProperties,
    private val clock: Clock,
) {
    @GetMapping("/ping")
    @Operation(operationId = "ping", summary = "Public liveness check with the running version")
    fun ping() =
        PingResponse(
            app = APP_NAME,
            version = buildProperties.version ?: "unknown",
            time = clock.instant().truncatedTo(ChronoUnit.SECONDS),
        )

    companion object {
        const val APP_NAME = "lijstr"
    }
}

data class PingResponse(
    val app: String,
    val version: String,
    val time: Instant,
)
