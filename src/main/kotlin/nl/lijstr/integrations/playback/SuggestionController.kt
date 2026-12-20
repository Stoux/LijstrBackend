package nl.lijstr.integrations.playback

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.EpisodeRef
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

data class PlaybackSuggestionView(
    val id: Long,
    val title: TitleSummary,
    /** Shows: the episodes played, in play order. */
    val episodes: List<EpisodeRef>,
    val connectionName: String,
    /** When each play finished, oldest first. */
    val playedAt: List<OffsetDateTime>,
    val createdAt: OffsetDateTime,
)

data class ConfirmRequest(
    /** Shows: only these episodes; null = all played. */
    val episodeIds: Set<Long>? = null,
)

data class BatchRequest(
    val ids: List<Long>,
)

data class ConfirmResult(
    val watches: Int,
)

/** The "Heb je dit gezien?" inbox for playback: confirm logs the watch, dismiss drops it. */
@RestController
@Tag(name = "integrations")
class SuggestionController(
    private val currentUsers: CurrentUsers,
    private val store: PlaybackStore,
    private val connections: ConnectionStore,
    private val titles: CatalogTitles,
    private val catalog: Catalog,
) {
    @GetMapping("/me/suggestions")
    @Operation(operationId = "listPlaybackSuggestions", summary = "Open playback suggestions, newest first")
    fun list(
        @RequestParam(defaultValue = "nl") lang: String,
    ): List<PlaybackSuggestionView> {
        val me = currentUsers.require()
        val open = store.open(me.id)
        val plays = store.plays(open.map { it.id })
        val summaries = titles.summaries(open.map { it.titleId }, Lang.of(lang))
        val episodes = catalog.episodeRefs(open.flatMap { it.episodeIds })
        val names = open.map { it.connectionId }.toSet().associateWith { connections.find(it)?.name.orEmpty() }
        return open.mapNotNull { s ->
            val title = summaries[s.titleId] ?: return@mapNotNull null
            PlaybackSuggestionView(
                s.id,
                title,
                s.episodeIds.mapNotNull(episodes::get).sortedWith(compareBy({ it.season }, { it.number })),
                names[s.connectionId].orEmpty(),
                plays[s.id].orEmpty().map { it.playedAt },
                s.createdAt,
            )
        }
    }

    @PostMapping("/me/suggestions/{id}/confirm")
    @Operation(operationId = "confirmPlaybackSuggestion", summary = "Log the played movie or episodes as watched")
    fun confirm(
        @PathVariable id: Long,
        @RequestBody(required = false) body: ConfirmRequest?,
    ): ConfirmResult = ConfirmResult(store.confirm(open(id), body?.episodeIds))

    @PostMapping("/me/suggestions/{id}/dismiss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "dismissPlaybackSuggestion")
    fun dismiss(
        @PathVariable id: Long,
    ) = store.dismiss(open(id).id)

    @PostMapping("/me/suggestions/confirm")
    @Operation(operationId = "confirmPlaybackSuggestions", summary = "Batch confirm, e.g. a binge")
    fun confirmAll(
        @RequestBody body: BatchRequest,
    ): ConfirmResult {
        val all = body.ids.distinct().map(::open)
        return ConfirmResult(all.sumOf { store.confirm(it, null) })
    }

    /** The current user's own unresolved playback suggestion; anything else is a 404. */
    private fun open(id: Long): Suggestion {
        val me = currentUsers.require()
        return store.find(id)?.takeIf { it.userId == me.id && it.resolved == null }
            ?: throw ApiException(ErrorCode.NOT_FOUND)
    }
}
