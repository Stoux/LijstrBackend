package nl.lijstr.stats.service

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.stats.calculation.Period
import nl.lijstr.stats.calculation.StatsType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** Stats (personal and group) and Year in Review. */
@RestController
@Tag(name = "stats")
class StatsController(
    private val currentUsers: CurrentUsers,
    private val stats: StatsService,
    private val yir: YirService,
) {
    @GetMapping("/me/stats")
    @Operation(
        operationId = "myStats",
        summary = "Your stats for a period (12m | year | all) and type (all | movie | show)",
    )
    fun mine(
        @RequestParam(defaultValue = "12m") period: String,
        @RequestParam(defaultValue = "all") type: String,
    ): PersonalStatsResponse = stats.personal(currentUsers.require().id, Period.of(period), StatsType.of(type))

    @GetMapping("/groups/{slug}/stats")
    @Operation(
        operationId = "groupStats",
        summary = "Group stats; a public group's also for outsiders, over its public profiles",
    )
    fun group(
        @PathVariable slug: String,
        @RequestParam(defaultValue = "12m") period: String,
        @RequestParam(defaultValue = "all") type: String,
    ): GroupStatsResponse = stats.group(currentUsers.current()?.id, slug, Period.of(period), StatsType.of(type))

    @GetMapping("/me/yir")
    @Operation(operationId = "myYirYears", summary = "Year in Review years with their state")
    fun years(): List<YirYear> = yir.years(currentUsers.require().id)

    @GetMapping("/me/yir/{year}")
    @Operation(operationId = "myYir", summary = "Year in Review cards, plus the group's with ?group=slug")
    fun review(
        @PathVariable year: Int,
        @RequestParam(required = false) group: String?,
    ): YirResponse = yir.review(currentUsers.require().id, year, group)
}
