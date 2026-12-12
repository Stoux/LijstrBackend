package nl.lijstr.movienight.together

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "movie-night")
class TogetherController(
    private val currentUsers: CurrentUsers,
    private val together: TogetherService,
) {
    @GetMapping("/together")
    @Operation(
        operationId = "watchTogether",
        summary = "Samen kijken: films you and the people picked want and none of you saw",
    )
    fun together(
        @RequestParam(defaultValue = "") users: List<Long>,
    ): TogetherResponse = together.of(currentUsers.requirePermission(Permission.MOVIES).id, users)
}
