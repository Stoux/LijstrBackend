package nl.lijstr.catalog.order

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

data class SuggestOrderRequest(
    @field:NotBlank val groupId: String,
    @field:Size(max = 500) val note: String? = null,
)

data class SetOrderRequest(
    /** null = back to aired order. */
    val groupId: String? = null,
)

data class OrderSuggestionView(
    val id: Long,
    val show: TitleSummary?,
    val groupId: String,
    val groupName: String?,
    val suggestedBy: UserRef?,
    val note: String?,
    val createdAt: OffsetDateTime,
    /** The show's order right now. */
    val currentOrder: String,
)

/** Episode order: TMDB's groups for the show page picker, suggestions, and the admin queue. */
@RestController
@Tag(name = "shows")
class EpisodeOrderController(
    private val currentUsers: CurrentUsers,
    private val orders: EpisodeOrders,
    private val suggestions: EpisodeOrderSuggestions,
    private val titles: CatalogTitles,
    private val users: UserDirectory,
    private val audit: AuditLog,
) {
    @GetMapping("/shows/{id}/episode-groups")
    @Operation(operationId = "listEpisodeGroups", summary = "TMDB's alternative episode orders for a show")
    fun groups(
        @PathVariable id: Long,
    ): List<EpisodeGroupRef> {
        currentUsers.requirePermission(Permission.SHOWS)
        return orders.groups(id)
    }

    @PostMapping("/shows/{id}/episode-order-suggestions")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "suggestEpisodeOrder", summary = "Suggest a TMDB episode group; lands in the admin queue")
    fun suggest(
        @PathVariable id: Long,
        @Valid @RequestBody body: SuggestOrderRequest,
    ): OrderSuggestionView {
        val me = currentUsers.requirePermission(Permission.SHOWS)
        return views(listOf(suggestions.suggest(id, body.groupId, body.note, me.id))).single()
    }

    @GetMapping("/admin/episode-order-suggestions")
    @Operation(operationId = "adminListEpisodeOrderSuggestions", summary = "Open suggestions, oldest first")
    fun open(): List<OrderSuggestionView> {
        currentUsers.requirePermission(Permission.ADMIN)
        return views(suggestions.open())
    }

    @PostMapping("/admin/episode-order-suggestions/{id}/approve")
    @Operation(operationId = "adminApproveEpisodeOrderSuggestion", summary = "Switch the show to the suggested order")
    fun approve(
        @PathVariable id: Long,
    ): EpisodeOrder {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        return suggestions.approve(id, admin.id)
    }

    @PostMapping("/admin/episode-order-suggestions/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminRejectEpisodeOrderSuggestion")
    fun reject(
        @PathVariable id: Long,
    ) {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        suggestions.reject(id, admin.id)
    }

    @PutMapping("/admin/shows/{id}/episode-order")
    @Operation(operationId = "adminSetEpisodeOrder", summary = "Pick a TMDB episode group, or null for aired order")
    fun set(
        @PathVariable id: Long,
        @RequestBody body: SetOrderRequest,
    ): EpisodeOrder {
        val admin = currentUsers.requirePermission(Permission.ADMIN)
        val before = orders.current(id)
        return orders.apply(id, body.groupId).also {
            audit.record(
                admin.id,
                "episode_order.set",
                AuditTarget("title", id),
                mapOf("groupId" to before.groupId),
                mapOf("groupId" to it.groupId),
            )
        }
    }

    private fun views(list: List<OrderSuggestion>): List<OrderSuggestionView> {
        val shows = titles.summaries(list.map { it.titleId }, Lang.NL)
        val people = users.refs(list.map { it.suggestedBy }).associateBy { it.id }
        val orderOf = list.map { it.titleId }.distinct().associateWith { orders.current(it).order }
        return list.map {
            OrderSuggestionView(
                it.id,
                shows[it.titleId],
                it.groupId,
                it.groupName,
                people[it.suggestedBy],
                it.note,
                it.createdAt,
                orderOf.getValue(it.titleId),
            )
        }
    }
}
