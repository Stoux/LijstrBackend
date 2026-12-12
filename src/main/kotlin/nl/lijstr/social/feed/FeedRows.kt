package nl.lijstr.social.feed

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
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
)

/**
 * Who sees what, decided at read time: activity on a title by members whose films or shows the
 * viewer sees through the group (deactivated people's history stays), group news of this group.
 */
@Component
class FeedRows(
    private val db: DSLContext,
    private val visibility: VisibilityService,
    private val catalog: Catalog,
) {
    fun read(
        viewer: Long,
        group: ViewedGroup,
        kinds: Set<String>,
        window: Pair<Cursor?, OffsetDateTime?>,
        limit: Int,
        lang: Lang,
    ): VisibleRows {
        val groupId = group.ref.id
        val films =
            if (group.moviesEnabled) {
                visibility.historyOwners(
                    viewer,
                    ContentKind.MOVIES,
                    groupId,
                )
            } else {
                emptySet()
            }
        val shows = if (group.showsEnabled) visibility.historyOwners(viewer, ContentKind.SHOWS, groupId) else emptySet()
        val members = visibility.visibleMembers(viewer, groupId)
        val (before, since) = window
        val rows =
            db
                .selectFrom(ACTIVITY)
                .where(
                    DSL.or(
                        ACTIVITY.GROUP_ID.eq(groupId).and(ACTIVITY.ACTOR_ID.`in`(members)),
                        ACTIVITY.GROUP_ID.isNull.and(ACTIVITY.TITLE_ID.isNotNull).and(
                            ACTIVITY.ACTOR_ID.`in`(films + shows),
                        ),
                    ),
                    ACTIVITY.KIND.`in`(kinds),
                    before?.let { DSL.row(ACTIVITY.AT, ACTIVITY.ID).lt(it.at, it.id) } ?: DSL.noCondition(),
                    since?.let { ACTIVITY.AT.ge(it) } ?: DSL.noCondition(),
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
                    row.groupId != null -> enabled(group, title.kind)
                    title.kind == TitleKind.SHOW -> row.actorId in shows
                    else -> row.actorId in films
                }
            }
        return VisibleRows(
            visible,
            titles,
            rows.lastOrNull()?.let { Cursor(it.at, it.id) }.takeIf { rows.size == limit },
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
                "watching" to setOf("show_started", "show_finished", "show_stopped"),
                "episodes" to setOf("episode"),
                "comments" to setOf("comment", "episode_comment", "reply"),
                "wish" to setOf("wish"),
                "added" to setOf("group_title_added"),
                "lists" to setOf("list_item_added"),
                "members" to setOf("member_joined"),
            )

        fun kinds(types: Collection<String>?): Set<String> =
            types?.takeIf { it.isNotEmpty() }?.flatMap { TYPES[it].orEmpty() }?.toSet()
                ?: TYPES.values.flatten().toSet()

        fun typeOf(kind: String): String? = TYPES.entries.firstOrNull { kind in it.value }?.key
    }
}
