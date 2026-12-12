package nl.lijstr.integrations.request

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Positive
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.integrations.MediaRequests
import nl.lijstr.integrations.RequestPlaced
import nl.lijstr.integrations.RequestTarget
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class PlaceRequest(
    @field:Positive val titleId: Long,
    val connectionId: Long? = null,
    /** Shows only; empty = all seasons. */
    val seasons: List<Int> = emptyList(),
)

/** The request dialog on movie and show pages. */
@RestController
@Tag(name = "integrations")
class RequestController(
    private val currentUsers: CurrentUsers,
    private val requests: MediaRequests,
) {
    @GetMapping("/me/request-targets")
    @Operation(operationId = "listRequestTargets", summary = "Seerr connections you may request through")
    fun targets(): List<RequestTarget> = requests.requestTargets(currentUsers.require().id)

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "placeRequest", summary = "Request a title in Seerr as your linked account")
    fun place(
        @Valid @RequestBody body: PlaceRequest,
    ): RequestPlaced = requests.request(currentUsers.require().id, body.titleId, body.connectionId, body.seasons)
}
