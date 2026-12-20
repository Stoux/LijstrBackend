package nl.lijstr.social.inbox

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.SocialReads
import nl.lijstr.opinions.Spot
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.social.calculation.InboxActors
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.calculation.InboxSection
import nl.lijstr.social.feed.Cursor
import nl.lijstr.social.feed.Ep
import nl.lijstr.social.feed.FeedItems
import nl.lijstr.social.feed.TitleCard
import nl.lijstr.social.live.Live
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class InboxEntry(
    val id: Long,
    val kind: InboxKind,
    val section: InboxSection,
    val at: OffsetDateTime,
    val read: Boolean,
    val done: Boolean,
    /** The newest few people of a bundle, newest first. */
    val actors: List<UserRef>,
    /** People beyond [actors]. */
    val more: Int,
    val title: TitleCard?,
    val episode: Ep?,
    /**
     * Kind specific (see m5-social.md); reply / mention also carry `bodyMd` (the comment or review),
     * `spoiler` when it's marked as one or past your progress, and what it answers, `answeredMd`.
     */
    val ref: Map<String, Any?>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class InboxPage(
    /** Unread per section. */
    val counts: Map<String, Int>,
    val items: List<InboxEntry>,
    val next: String?,
)

data class ReadRequest(
    /** None = everything. */
    val ids: List<Long>? = null,
)

@RestController
@Tag(name = "me")
class InboxController(
    private val store: InboxStore,
    private val live: Live,
    private val users: UserDirectory,
    private val catalog: Catalog,
    private val reads: SocialReads,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/me/inbox")
    @Operation(operationId = "myInbox", summary = "Notifications, newest first; done ones drop out")
    fun inbox(
        @Parameter(description = "all, playback, with, yours, reminders, episodes, group")
        @RequestParam(defaultValue = "all")
        section: String,
        @RequestParam(required = false) before: String?,
        @RequestParam(defaultValue = "50") limit: Int,
    ): InboxPage {
        val userId = currentUsers.require().id
        val tab =
            if (section ==
                "all"
            ) {
                null
            } else {
                InboxSection.of(section)
                    ?: throw ApiException(ErrorCode.BAD_REQUEST, "Unknown section", "invalid_section")
            }
        val records =
            store.page(
                userId,
                tab,
                Cursor.parse(before)?.let { it.at to it.id },
                limit.coerceIn(1, LIMIT_MAX),
            )
        val refs = withBodies(records.associate { it.id to store.refOf(it) }, userId)
        val people =
            users
                .refs(
                    records
                        .flatMap {
                            it.actorIds
                                .orEmpty()
                                .filterNotNull()
                                .take(InboxActors.SHOWN)
                        }.toSet(),
                ).associateBy { it.id }
        val titles = catalog.listMeta(records.mapNotNull { it.titleId }.toSet(), Lang.of(users.uiLang(userId))).titles
        val episodes = catalog.episodeRefs(refs.values.mapNotNull { (it["episodeId"] as? Number)?.toLong() }.toSet())
        val items =
            records.mapNotNull { record ->
                val kind = InboxKind.of(record.kind) ?: return@mapNotNull null
                val actors = record.actorIds.orEmpty().filterNotNull()
                val episode = (refs.getValue(record.id)["episodeId"] as? Number)?.toLong()?.let(episodes::get)
                InboxEntry(
                    record.id,
                    kind,
                    kind.section,
                    record.createdAt,
                    record.readAt != null,
                    record.doneAt != null,
                    actors.take(InboxActors.SHOWN).mapNotNull(people::get),
                    InboxActors.more(actors),
                    record.titleId?.let(titles::get)?.let(FeedItems::card),
                    episode?.let { Ep(it.id, it.season, it.number) },
                    refs.getValue(record.id),
                )
            }
        val next =
            records.lastOrNull()?.takeIf { records.size == limit }?.let {
                Cursor(
                    it.createdAt,
                    it.id,
                ).toString()
            }
        return InboxPage(store.badge(userId).sections, items, next)
    }

    @PostMapping("/me/inbox/read")
    @Operation(operationId = "readInbox", summary = "Marks the given items read, or everything")
    fun read(
        @RequestBody(required = false) request: ReadRequest?,
    ): ResponseEntity<Unit> {
        val userId = currentUsers.require().id
        store.read(userId, request?.ids)
        live.badge(userId) { store.badge(userId) }
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/me/inbox/{id}/done")
    @Operation(operationId = "doneInboxItem", summary = "Dealt with: leaves the inbox")
    fun done(
        @PathVariable id: Long,
    ): ResponseEntity<Unit> {
        val userId = currentUsers.require().id
        if (!store.done(userId, id)) throw ApiException(ErrorCode.NOT_FOUND)
        live.badge(userId) { store.badge(userId) }
        return ResponseEntity.noContent().build()
    }

    /** Adds the comment or review as it reads now: gone once deleted or hidden. */
    private fun withBodies(
        refs: Map<Long, Map<String, Any?>>,
        userId: Long,
    ): Map<Long, Map<String, Any?>> {
        val ids = refs.values.mapNotNull { it.id("commentId") }.toSet()
        val bodies = reads.comments(ids, userId)
        val answered = reads.answered(ids)
        val reviews = reads.ratings(refs.values.mapNotNull { it.id("ratingId") }.toSet(), userId)

        fun spot(ref: Map<String, Any?>) =
            reviews[ref.id("ratingId")]?.let { Spot(it.titleId, (ref["season"] as? Number)?.toInt(), null) }
        val gated = reads.gated(userId, refs.values.mapNotNull(::spot))
        return refs.mapValues { (_, ref) ->
            val comment = ref.id("commentId")
            val review = ref.id("ratingId")
            when {
                comment != null -> {
                    val body = bodies[comment]
                    ref + ("bodyMd" to body?.bodyMd) + ("spoiler" to (body?.spoiler == true)) +
                        ("answeredMd" to answered[comment])
                }

                review != null -> {
                    val body = reviews[review]
                    ref + ("bodyMd" to body?.review) + ("spoiler" to (body?.spoiler == true || spot(ref) in gated))
                }

                else -> {
                    ref
                }
            }
        }
    }

    private fun Map<String, Any?>.id(key: String): Long? = (this[key] as? Number)?.toLong()

    private companion object {
        const val LIMIT_MAX = 100
    }
}
