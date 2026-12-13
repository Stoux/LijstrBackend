package nl.lijstr.social.feed

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Lang
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.ReviewerPins
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.social.calculation.Bundling
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedPage(
    val items: List<FeedItem>,
    /** Pass as `before` for the next page; absent at the end. */
    val next: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedWeek(
    val ratings: Int,
    val episodes: Int,
    val comments: Int,
    val busiest: UserRef?,
)

data class WatchingNow(
    val show: TitleCard,
    val people: List<UserRef>,
)

data class FeedSummary(
    /** Per filter chip, over the last week. */
    val counts: Map<String, Int>,
    val week: FeedWeek,
    val watching: List<WatchingNow>,
    val mostReactions: List<FeedItem>,
)

@Service
class Feed(
    private val rows: FeedRows,
    private val items: FeedItems,
    private val users: UserDirectory,
    private val clock: Clock,
) {
    fun page(
        viewer: Long,
        groups: List<ViewedGroup>,
        types: List<String>?,
        window: FeedWindow,
        limit: Int,
    ): FeedPage {
        val visible = rows.read(viewer, groups, FeedRows.kinds(types), window, limit, lang(viewer))
        return FeedPage(items.of(viewer, visible), visible.last?.toString())
    }

    fun summary(
        viewer: Long,
        groups: List<ViewedGroup>,
    ): FeedSummary {
        val since = OffsetDateTime.now(clock).minus(WEEK)
        val visible =
            rows.read(
                viewer,
                groups,
                FeedRows.kinds(null),
                FeedWindow(since = since),
                SUMMARY_MAX,
                lang(viewer),
            )
        val week = visible.rows
        val counts = week.groupingBy { FeedRows.typeOf(it.kind) ?: it.kind }.eachCount()
        val refs = users.refs(week.map { it.actorId }.toSet()).associateBy { it.id }
        val watching =
            week
                .filter { it.kind == Bundling.EPISODE }
                .groupBy { it.titleId }
                .mapNotNull { (title, run) ->
                    val meta = title?.let(visible.titles::get) ?: return@mapNotNull null
                    WatchingNow(FeedItems.card(meta), run.map { it.actorId }.distinct().mapNotNull(refs::get))
                }.sortedByDescending { it.people.size }
                .take(WATCHING_MAX)
        val reacted = week.filter { it.ratingId != null || it.commentId != null }
        val most =
            items
                .of(viewer, visible.copy(rows = reacted))
                .filter { item -> item.reactions.isNotEmpty() }
                .sortedByDescending { item -> item.reactions.sumOf { it.count } }
                .take(MOST_MAX)
        return FeedSummary(
            counts,
            FeedWeek(
                ratings = (counts["ratings"] ?: 0) + (counts["reviews"] ?: 0),
                episodes = counts["episodes"] ?: 0,
                comments = counts["comments"] ?: 0,
                busiest =
                    week
                        .groupingBy { it.actorId }
                        .eachCount()
                        .maxByOrNull { it.value }
                        ?.key
                        ?.let(refs::get),
            ),
            watching,
            most,
        )
    }

    private fun lang(viewer: Long) = Lang.of(users.uiLang(viewer))

    private companion object {
        val WEEK: Duration = Duration.ofDays(7)
        const val SUMMARY_MAX = 2_000
        const val WATCHING_MAX = 6
        const val MOST_MAX = 3
    }
}

@RestController
@Tag(name = "social")
class FeedController(
    private val feed: Feed,
    private val visibility: VisibilityService,
    private val groups: UserGroupsLookup,
    private val pins: ReviewerPins,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/feed")
    @Operation(operationId = "feed", summary = "Activity in all your groups (or one), newest first, bundled, once each")
    fun feed(
        @Parameter(description = "Only this group (slug)") @RequestParam(required = false) group: String?,
        @Parameter(description = "`next` of the page before") @RequestParam(required = false) before: String?,
        @Parameter(
            description = "Filter chips: ratings, reviews, watching, episodes, comments, wish, added, lists, members",
        )
        @RequestParam(required = false)
        types: List<String>?,
        @RequestParam(defaultValue = "40") limit: Int,
        @Parameter(description = "`pins`: only your pinned reviewers") @RequestParam(required = false) reviewers:
            String?,
    ): FeedPage {
        val viewer = currentUsers.require().id
        val actors =
            when (reviewers) {
                null -> null
                PINS -> pins.of(viewer).toSet()
                else -> throw ApiException(ErrorCode.BAD_REQUEST, "reviewers=pins", "invalid_reviewers")
            }
        val window = FeedWindow(before = Cursor.parse(before), actors = actors)
        return feed.page(viewer, scope(viewer, group), types, window, limit.coerceIn(1, LIMIT_MAX))
    }

    @GetMapping("/feed/summary")
    @Operation(operationId = "feedSummary", summary = "The feed's side panel: this week in your groups (or one)")
    fun summary(
        @Parameter(description = "Only this group (slug)") @RequestParam(required = false) group: String?,
    ): FeedSummary {
        val viewer = currentUsers.require().id
        return feed.summary(viewer, scope(viewer, group))
    }

    /** Your groups, or the one asked for; the feed is for members only. */
    private fun scope(
        viewer: Long,
        slug: String?,
    ): List<ViewedGroup> =
        if (slug == null) {
            groups.groupsOf(viewer).mapNotNull {
                visibility.visibleGroup(viewer, it.slug)?.takeIf { group ->
                    group.member
                }
            }
        } else {
            listOf(
                visibility.visibleGroup(viewer, slug)?.takeIf { it.member } ?: throw ApiException(ErrorCode.NOT_FOUND),
            )
        }

    private companion object {
        const val LIMIT_MAX = 100
        const val PINS = "pins"
    }
}
