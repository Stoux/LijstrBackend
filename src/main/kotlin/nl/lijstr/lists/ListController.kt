package nl.lijstr.lists

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

data class NewList(
    @field:NotBlank @field:Size(max = NAME_MAX) val name: String,
    @field:Size(max = DESCRIPTION_MAX) val description: String? = null,
    @field:Schema(
        description = "Slug of your group for a group list; absent = your own list",
    ) val group: String? = null,
)

data class ListChanges(
    @field:Size(min = 1, max = NAME_MAX) val name: String? = null,
    @field:Size(max = DESCRIPTION_MAX) val description: String? = null,
)

data class NewItem(
    val titleId: Long,
    @field:Size(max = NOTE_MAX) val note: String? = null,
)

data class ItemNote(
    @field:Size(max = NOTE_MAX) val note: String? = null,
)

data class ListOrder(
    @field:Size(max = ORDER_MAX) val titleIds: List<Long>,
)

private const val NAME_MAX = 100
private const val DESCRIPTION_MAX = 2_000
private const val NOTE_MAX = 500
private const val ORDER_MAX = 5_000

@RestController
@Tag(name = "lists")
class ListController(
    private val lists: Lists,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
) {
    @GetMapping("/lists")
    @Operation(operationId = "getLists", summary = "Your lists and your groups' lists")
    fun overview(): ListOverview = lists.overview(currentUsers.require().id)

    @GetMapping("/users/{username}/lists")
    @Operation(
        operationId = "getUserLists",
        summary = "Someone's own lists for their profile; empty unless you share a group (logged in only)",
    )
    fun ofUser(
        @PathVariable username: String,
    ): List<ListSummary> {
        val viewer = currentUsers.require().id
        val owner = users.idOf(username) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return lists.ofUser(viewer, owner)
    }

    @GetMapping("/lists/{id}")
    @Operation(operationId = "getList")
    fun get(
        @PathVariable id: Long,
    ): ListDetail = lists.detail(currentUsers.require(), id)

    @PostMapping("/lists")
    @Operation(operationId = "createList")
    fun create(
        @Valid @RequestBody body: NewList,
    ): ResponseEntity<ListDetail> {
        val viewer = currentUsers.require()
        val id = lists.create(viewer.id, body.name, body.description, body.group)
        return ResponseEntity.status(CREATED).body(lists.detail(viewer, id))
    }

    @PatchMapping("/lists/{id}")
    @Operation(operationId = "updateList")
    fun update(
        @PathVariable id: Long,
        @Valid @RequestBody body: ListChanges,
    ): ListDetail {
        val viewer = currentUsers.require()
        lists.update(viewer.id, id, body.name, body.description)
        return lists.detail(viewer, id)
    }

    @DeleteMapping("/lists/{id}")
    @Operation(operationId = "deleteList", summary = "Your own list, or a group list as admin")
    fun delete(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        lists.delete(currentUsers.require(), id)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/lists/{id}/items")
    @Operation(operationId = "addListItem", summary = "Appends; already on the list = no change")
    fun add(
        @PathVariable id: Long,
        @Valid @RequestBody body: NewItem,
    ): ListDetail {
        val viewer = currentUsers.require()
        lists.addItem(viewer.id, id, body.titleId, body.note)
        return lists.detail(viewer, id)
    }

    @PatchMapping("/lists/{id}/items/{titleId}")
    @Operation(operationId = "updateListItem")
    fun note(
        @PathVariable id: Long,
        @PathVariable titleId: Long,
        @Valid @RequestBody body: ItemNote,
    ): ListDetail {
        val viewer = currentUsers.require()
        lists.note(viewer.id, id, titleId, body.note)
        return lists.detail(viewer, id)
    }

    @DeleteMapping("/lists/{id}/items/{titleId}")
    @Operation(operationId = "removeListItem")
    fun remove(
        @PathVariable id: Long,
        @PathVariable titleId: Long,
    ): ListDetail {
        val viewer = currentUsers.require()
        lists.removeItem(viewer.id, id, titleId)
        return lists.detail(viewer, id)
    }

    @PutMapping("/lists/{id}/order")
    @Operation(operationId = "reorderList")
    fun order(
        @PathVariable id: Long,
        @Valid @RequestBody body: ListOrder,
    ): ListDetail {
        val viewer = currentUsers.require()
        lists.reorder(viewer.id, id, body.titleIds)
        return lists.detail(viewer, id)
    }

    private companion object {
        const val CREATED = 201
    }
}
