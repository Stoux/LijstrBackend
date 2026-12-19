package nl.lijstr.social.feed

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.GroupRef
import nl.lijstr.platform.jooq.Tables.ACTIVITY
import nl.lijstr.platform.jooq.tables.records.ActivityRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/** Newest first; [before] = the last item's `at` + id. */
data class Cursor(
    val at: OffsetDateTime,
    val id: Long,
) {
    override fun toString() = "${at.toInstant()}_$id"

    companion object {
        fun parse(text: String?): Cursor? =
            text?.split('_')?.takeIf { it.size == 2 }?.let { (at, id) ->
                runCatching { Cursor(OffsetDateTime.parse(at), id.toLong()) }.getOrNull()
            }
    }
}

/** Activity rows [viewer] may see in a group's feed, with the titles they're about. */
data class VisibleRows(
    val rows: List<ActivityRecord>,
    val titles: Map<Long, FilmMeta>,
    /** The last row read, visible or not, to page on. */
    val last: Cursor?,
    /** The groups read, for group news. */
    val groups: Map<Long, GroupRef> = emptyMap(),
    /** Read by someone outside the group: members-only text stays out. */
    val outsider: Boolean = false,
)

/** Which slice of the feed: older than [before], newer than [since], by [actors] only (reviewer pins). */
data class FeedWindow(
    val before: Cursor? = null,
    val since: OffsetDateTime? = null,
    val actors: Set<Long>? = null,
)

/**
 * Who sees what, decided at read time: activity on a title by members whose films or shows the
 * viewer sees through a group (deactivated people's history stays), and news of those groups.
 */
@Component
class FeedRows(
    private val db: DSLContext,
    private val visibility: VisibilityService,
    private val catalog: Catalog,
) {
    /**
     * One feed over [groups]: a title row shows once when its actor is visible for that kind of
     * title in any of them; group news shows for each of those groups.
     */
    fun read(
        viewer: Long?,
        groups: List<ViewedGroup>,
        kinds: Set<String>,
        window: FeedWindow,
        limit: Int,
        lang: Lang,
    ): VisibleRows {
        val films =
            groups
                .filter {
                    it.moviesEnabled
                }.flatMap { visibility.historyOwners(viewer, ContentKind.MOVIES, it.ref.id) }
                .toSet()
        val shows =
            groups
                .filter {
                    it.showsEnabled
                }.flatMap { visibility.historyOwners(viewer, ContentKind.SHOWS, it.ref.id) }
                .toSet()
        val news =
            groups.map {
                ACTIVITY.GROUP_ID
                    .eq(
                        it.ref.id,
                    ).and(ACTIVITY.ACTOR_ID.`in`(visibility.visibleMembers(viewer, it.ref.id)))
            }
        val byId = groups.associateBy { it.ref.id }
        val (before, since, actors) = window
        val rows =
            db
                .selectFrom(ACTIVITY)
                .where(
                    DSL.or(
                        news +
                            ACTIVITY.GROUP_ID.isNull.and(ACTIVITY.TITLE_ID.isNotNull).and(
                                ACTIVITY.ACTOR_ID.`in`(films + shows),
                            ),
                    ),
                    ACTIVITY.KIND.`in`(kinds),
                    before?.let { DSL.row(ACTIVITY.AT, ACTIVITY.ID).lt(it.at, it.id) } ?: DSL.noCondition(),
                    since?.let { ACTIVITY.AT.ge(it) } ?: DSL.noCondition(),
                    actors?.let { ACTIVITY.ACTOR_ID.`in`(it) } ?: DSL.noCondition(),
                ).orderBy(ACTIVITY.AT.desc(), ACTIVITY.ID.desc())
                .limit(limit)
                .fetch()
        val titles = catalog.listMeta(rows.mapNotNull { it.titleId }.toSet(), lang).titles
        val visible =
            rows.filter { row ->
                val title = row.titleId?.let(titles::get)
                when {
                    row.titleId == null -> true
                    title == null -> false
                    row.groupId != null -> byId[row.groupId]?.let { enabled(it, title.kind) } == true
                    title.kind == TitleKind.SHOW -> row.actorId in shows
                    else -> row.actorId in films
                }
            }
        return VisibleRows(
            visible,
            titles,
            rows.lastOrNull()?.let { Cursor(it.at, it.id) }.takeIf { rows.size == limit },
            byId.mapValues { it.value.ref },
            outsider = groups.any { !it.member },
        )
    }

    private fun enabled(
        group: ViewedGroup,
        kind: TitleKind,
    ) = if (kind == TitleKind.SHOW) group.showsEnabled else group.moviesEnabled

    companion object {
        /** Filter chips to stored kinds. */
        val TYPES: Map<String, Set<String>> =
            mapOf(
                "ratings" to setOf("rating", "season_rating"),
                "reviews" to setOf("review"),
                "watching" to setOf("show_started", "show_finished", "show_stopped", "rewatch"),
                "episodes" to setOf("episode"),
                "comments" to setOf("comment", "episode_comment", "reply"),
                "wish" to setOf("wish"),
                "added" to setOf("group_title_added"),
                "lists" to setOf("list_item_added"),
                "members" to setOf("member_joined"),
            )

        /** What a public group's feed shows to outsiders: no comments, and not who watches what when. */
        val PUBLIC_KINDS: Set<String> = listOf("ratings", "reviews", "added").flatMap(TYPES::getValue).toSet()

        fun kinds(types: Collection<String>?): Set<String> =
            types?.takeIf { it.isNotEmpty() }?.flatMap { TYPES[it].orEmpty() }?.toSet()
                ?: TYPES.values.flatten().toSet()

        fun typeOf(kind: String): String? = TYPES.entries.firstOrNull { kind in it.value }?.key
    }
}
