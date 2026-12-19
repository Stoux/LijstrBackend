package nl.lijstr.social.feed

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.EpisodeRef
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.TitleKind
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.CommentBrief
import nl.lijstr.opinions.RatingBrief
import nl.lijstr.opinions.SocialReads
import nl.lijstr.opinions.Spot
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.platform.jooq.tables.records.ActivityRecord
import nl.lijstr.social.calculation.Bundling
import nl.lijstr.social.calculation.FeedEntry
import nl.lijstr.social.calculation.FeedGroup
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import java.time.ZoneId

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleCard(
    val id: Long,
    /** `movie` or `show`. */
    val kind: String,
    val title: String,
    val subtitle: String?,
    val poster: String?,
)

data class Ep(
    val id: Long,
    val s: Int,
    val e: Int,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedRating(
    val id: Long,
    val s: Double?,
    val review: String?,
    val spoiler: Boolean,
    /** The score before, for "7 → 8". */
    val prev: Double?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedComment(
    val id: Long,
    /** Null once deleted or hidden. */
    val bodyMd: String?,
    val spoiler: Boolean,
    val parentId: Long?,
)

data class FeedList(
    val id: Long,
    val name: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedBundle(
    val count: Int,
    /** Distinct people, newest first. */
    val actors: List<UserRef>,
    /** Episode runs: the first and last episode. */
    val from: Ep?,
    val to: Ep?,
    val children: List<FeedItem>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FeedItem(
    val id: Long,
    val kind: String,
    val at: OffsetDateTime,
    val actor: UserRef,
    val title: TitleCard?,
    val season: Int?,
    val episode: Ep?,
    val rating: FeedRating?,
    val comment: FeedComment?,
    val list: FeedList?,
    /** Group news (title added, member joined, group list item): which group. */
    val group: GroupRef? = null,
    /** Beyond your progress: hidden behind "Toch lezen". */
    val gated: Boolean,
    val reactions: List<Reaction>,
    val replies: Int,
    val bundle: FeedBundle?,
)

/** Activity rows to feed items: bundled, with ratings, comments and spoiler gates filled in. */
@Component
class FeedItems(
    private val reads: SocialReads,
    private val catalog: Catalog,
    private val users: UserDirectory,
    private val json: JsonMapper,
) {
    fun of(
        viewer: Long?,
        visible: VisibleRows,
    ): List<FeedItem> {
        val rows = visible.rows.associateBy { it.id }
        val seasons = visible.rows.associate { it.id to season(it) }
        val entries = visible.rows.map { FeedEntry(it.id, it.kind, it.actorId, it.titleId, seasons[it.id], it.at) }
        val groups = Bundling.bundle(entries, AMSTERDAM)
        val context =
            Context(
                titles = visible.titles,
                seasons = seasons,
                actors = users.refs(visible.rows.map { it.actorId }.toSet()).associateBy { it.id },
                episodes = catalog.episodeRefs(visible.rows.mapNotNull { it.episodeId }.toSet()),
                ratings = reads.ratings(visible.rows.mapNotNull { it.ratingId }, viewer),
                comments = reads.comments(visible.rows.mapNotNull { it.commentId }, viewer),
                gated = reads.gated(viewer, visible.rows.mapNotNull { spot(it, seasons[it.id]) }),
                groups = visible.groups,
            )
        val items = groups.mapNotNull { group -> item(group, rows, context) }
        return if (visible.outsider) items.mapNotNull { forOutsider(it, context.ratings) } else items
    }

    /** A members-only review is just its score, and nothing at all without one. Reply counts stay inside. */
    private fun forOutsider(
        item: FeedItem,
        ratings: Map<Long, RatingBrief>,
    ): FeedItem? {
        val children = item.bundle?.children?.mapNotNull { forOutsider(it, ratings) }
        val open = item.copy(replies = 0, bundle = children?.let { item.bundle.copy(children = it) })
        val rating = item.rating
        return when {
            rating == null || ratings[rating.id]?.visibility == PUBLIC -> {
                open
            }

            rating.s == null -> {
                null
            }

            else -> {
                open.copy(
                    kind = if (item.kind == REVIEW) RATING else item.kind,
                    rating = rating.copy(review = null, spoiler = false),
                    reactions = emptyList(),
                )
            }
        }
    }

    private fun item(
        group: FeedGroup,
        rows: Map<Long, ActivityRecord>,
        context: Context,
    ): FeedItem? {
        val head = context.item(rows.getValue(group.head.id))
        if (head == null || group.children.isEmpty()) return head
        val children = group.children.mapNotNull { child -> rows[child.id]?.let(context::item) }
        val episodes = children.mapNotNull { it.episode }.sortedWith(compareBy({ it.s }, { it.e }))
        val bundle =
            FeedBundle(
                children.size,
                children.map { it.actor }.distinctBy { it.id },
                episodes.firstOrNull(),
                episodes.lastOrNull(),
                children,
            )
        return head.copy(gated = children.any { it.gated }, bundle = bundle)
    }

    private fun season(row: ActivityRecord): Int? = row.payload?.let { json.readTree(it.data()).get("season")?.asInt() }

    private fun spot(
        row: ActivityRecord,
        season: Int?,
    ): Spot? =
        row.titleId?.let { title ->
            when {
                row.episodeId != null -> Spot(title, null, row.episodeId)
                season != null -> Spot(title, season, null)
                else -> null
            }
        }

    private inner class Context(
        val titles: Map<Long, FilmMeta>,
        val seasons: Map<Long, Int?>,
        val actors: Map<Long, UserRef>,
        val episodes: Map<Long, EpisodeRef>,
        val ratings: Map<Long, RatingBrief>,
        val comments: Map<Long, CommentBrief>,
        val gated: Set<Spot>,
        val groups: Map<Long, GroupRef>,
    ) {
        fun item(row: ActivityRecord): FeedItem? {
            val actor = actors[row.actorId] ?: return null
            val rating = row.ratingId?.let(ratings::get)
            val comment = row.commentId?.let(comments::get)
            val episode = row.episodeId?.let(episodes::get)
            val season = seasons[row.id]
            return FeedItem(
                id = row.id,
                kind = if (row.kind == Bundling.EPISODE) EPISODES else row.kind,
                at = row.at,
                actor = actor,
                title = row.titleId?.let(titles::get)?.let(::card),
                season = season ?: episode?.season,
                episode = episode?.let { Ep(it.id, it.season, it.number) },
                rating = rating?.let { FeedRating(it.id, it.s, it.review, it.spoiler, it.prev) },
                comment = comment?.let { FeedComment(it.id, it.bodyMd, it.spoiler, it.parentId) },
                list = row.listId?.let { FeedList(it, listName(row)) },
                group = row.groupId?.let(groups::get),
                gated = spot(row, season) in gated,
                reactions = rating?.reactions ?: comment?.reactions ?: emptyList(),
                replies = rating?.replies ?: comment?.replies ?: 0,
                bundle = null,
            )
        }

        private fun listName(row: ActivityRecord): String =
            row.payload?.let { json.readTree(it.data()).get("listName")?.asString() }.orEmpty()
    }

    companion object {
        const val EPISODES = "episodes"
        private const val PUBLIC = "public"
        private const val REVIEW = "review"
        private const val RATING = "rating"
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")

        fun card(meta: FilmMeta) =
            TitleCard(
                meta.id,
                if (meta.kind ==
                    TitleKind.SHOW
                ) {
                    "show"
                } else {
                    "movie"
                },
                meta.title,
                meta.subtitle,
                meta.poster,
            )
    }
}
