package nl.lijstr.opinions.list

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import nl.lijstr.catalog.Catalog
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Permission
import nl.lijstr.identity.ReviewerPins
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Filled
import nl.lijstr.opinions.calculation.OpenTitle
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.requireTitle
import nl.lijstr.opinions.write.ImportHint
import nl.lijstr.opinions.write.ImportHints
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest

data class OpenEntry(
    val id: Long,
    val seenBy: Int,
    val groupAvg: Double?,
    val suggestedBy: Long? = null,
    /** Nog een cijfer and shows: the imported line ("In 2014: t/m S3 · ++"), the score input starts there. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val hint: ImportHint? = null,
    /** A media server saw you play it: "Gezien?" from playback. */
    val playback: Boolean = false,
)

data class OutstandingView(
    val todo: List<OpenEntry>,
    val forYou: List<OpenEntry>,
    val noScore: List<OpenEntry>,
    val notSeen: List<OpenEntry>,
    /** Shows on the group list you haven't answered that someone saw, now or in 2014; groupAvg absent. */
    val shows: List<OpenEntry> = emptyList(),
)

data class GroupProgress(
    val group: GroupRef,
    val open: OpenCounts,
    val filled: Filled,
)

data class PinsRequest(
    @field:Size(max = MAX_PINS) val userIds: List<Long>,
)

private const val MAX_PINS = 50

@RestController
@Tag(name = "films")
class FilmListController(
    private val films: FilmLists,
    private val visibility: VisibilityService,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groupLists: GroupLists,
    private val pins: ReviewerPins,
    private val coMembers: UserGroupsLookup,
    private val catalog: Catalog,
    private val hints: ImportHints,
    private val openShows: OpenShows,
) {
    @GetMapping("/groups/{slug}/films")
    @Operation(
        operationId = "getFilmSnapshot",
        summary = "The whole Films list of a group, shared by all members",
        description = "Send If-None-Match with the last ETag: 304 = keep what you have.",
    )
    fun snapshot(
        @PathVariable slug: String,
        @Parameter(description = "Text language when logged out (nl/en)") @RequestParam(required = false) lang: String?,
        @Parameter(description = "Only the N (at most 200) most recently added rows, without ETag: the first paint")
        @RequestParam(required = false)
        head: Int?,
        request: WebRequest,
    ): ResponseEntity<FilmSnapshot> {
        val viewer = currentUsers.current()?.id
        val group = group(viewer, slug)
        val language = users.langFor(viewer, lang)
        if (head != null) {
            val rows = films.head(group, language, head.coerceIn(1, HEAD_MAX))
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows)
        }
        val view = films.snapshot(group, language)
        // Weak: Tomcat won't gzip a response with a strong ETag, and the snapshot is big.
        val etag = "W/\"${view.etag}\""
        return if (request.checkNotModified(etag)) {
            ResponseEntity.status(NOT_MODIFIED).eTag(etag).build()
        } else {
            ResponseEntity
                .ok()
                .eTag(etag)
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(view.snapshot())
        }
    }

    @GetMapping("/groups/{slug}/films/me")
    @Operation(operationId = "getFilmOverlay", summary = "Your own answers on the list, pins and open counts")
    fun overlay(
        @PathVariable slug: String,
    ): FilmOverlay {
        val viewer = currentUsers.require().id
        return films.overlay(group(viewer, slug), viewer)
    }

    @GetMapping("/groups/{slug}/outstanding")
    @Operation(operationId = "getOutstanding", summary = "Openstaand: the four tabs, ids join the snapshot")
    fun outstanding(
        @PathVariable slug: String,
    ): OutstandingView {
        val viewer = currentUsers.require().id
        val group = group(viewer, slug)
        val (buckets, suggested) = films.outstanding(group, viewer)

        fun List<OpenTitle>.entries() =
            map {
                val playback = it.titleId in suggested && suggested[it.titleId] == null
                OpenEntry(it.titleId, it.seenBy, it.groupAverage, suggested[it.titleId], playback = playback)
            }
        val shows = openShows.of(group, viewer)
        val hinted = hints.of(viewer, buckets.noScore.map { it.titleId } + shows.map { it.id })
        return OutstandingView(
            buckets.todo.entries(),
            buckets.forYou.entries(),
            buckets.noScore.entries().map { it.copy(hint = hinted[it.id]) },
            buckets.notSeen.entries(),
            shows.map { it.copy(hint = hinted[it.id]) },
        )
    }

    @GetMapping("/me/dashboard/films")
    @Operation(
        operationId = "getDashboardFilms",
        summary = "Per group with films: open counts and how much you filled in",
    )
    fun dashboard(): List<GroupProgress> {
        val viewer = currentUsers.require().id
        return coMembers.groupsOf(viewer).mapNotNull { ref ->
            visibility.visibleGroup(viewer, ref.slug)?.takeIf { it.moviesEnabled }?.let {
                val overlay = films.overlay(it, viewer)
                GroupProgress(ref, overlay.open, overlay.filled)
            }
        }
    }

    @PostMapping("/groups/{slug}/titles/{titleId}")
    @Operation(operationId = "addToGroupList", summary = "Put a title on the group list (members)")
    fun add(
        @PathVariable slug: String,
        @PathVariable titleId: Long,
    ): ResponseEntity<Unit> {
        val viewer = currentUsers.require().id
        val group = member(viewer, slug)
        catalog.requireTitle(titleId)
        val added = groupLists.add(group.ref.id, titleId, viewer)
        return if (added) ResponseEntity.status(CREATED).build() else ResponseEntity.noContent().build()
    }

    @DeleteMapping("/groups/{slug}/titles/{titleId}")
    @Operation(
        operationId = "removeFromGroupList",
        summary = "Take a title off the list: whoever added it, or an admin",
    )
    fun remove(
        @PathVariable slug: String,
        @PathVariable titleId: Long,
    ): ResponseEntity<Unit> {
        val viewer = currentUsers.require()
        val group = member(viewer.id, slug)
        val addedBy = groupLists.addedBy(group.ref.id, titleId)
        if (addedBy != viewer.id && !viewer.has(Permission.ADMIN)) throw ApiException(ErrorCode.FORBIDDEN)
        groupLists.remove(group.ref.id, titleId)
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/me/reviewer-pins")
    @Operation(operationId = "setReviewerPins", summary = "Your reviewer columns, in order")
    fun pins(
        @Valid @RequestBody body: PinsRequest,
    ): List<Long> {
        val viewer = currentUsers.require().id
        val known = coMembers.coMemberIds(viewer)
        pins.replace(viewer, body.userIds.filter { it in known })
        return pins.of(viewer)
    }

    private fun group(
        viewer: Long?,
        slug: String,
    ): ViewedGroup =
        visibility.visibleGroup(viewer, slug)?.takeIf { it.moviesEnabled } ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun member(
        viewer: Long,
        slug: String,
    ): ViewedGroup = group(viewer, slug).takeIf { it.member } ?: throw ApiException(ErrorCode.NOT_FOUND)

    private companion object {
        const val NOT_MODIFIED = 304
        const val CREATED = 201
        const val HEAD_MAX = 200
    }
}
