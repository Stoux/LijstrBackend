package nl.lijstr.opinions

import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.opinions.comment.Feedback
import nl.lijstr.opinions.comment.FeedbackTarget
import nl.lijstr.opinions.list.FilmLists
import nl.lijstr.opinions.series.SeriesProgress
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.tables.records.CommentRecord
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.ShowStatus
import org.jooq.DSLContext
import org.jooq.TableField
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.LocalDate

/** A score / review version as the feed shows it; [prev] is the score of the version before. */
data class RatingBrief(
    val id: Long,
    val userId: Long,
    val titleId: Long,
    val s: Double?,
    val review: String?,
    val spoiler: Boolean,
    val prev: Double?,
    val replies: Int,
    val reactions: List<Reaction>,
    /** `public` or `members`: who may read the review. */
    val visibility: String,
)

/** A comment as the feed shows it; [bodyMd] null once deleted or hidden. */
data class CommentBrief(
    val id: Long,
    val authorId: Long,
    val titleId: Long,
    val bodyMd: String?,
    val spoiler: Boolean,
    val parentId: Long?,
    val replies: Int,
    val reactions: List<Reaction>,
)

/** Where in a show something sits, to gate it on the viewer's progress. */
data class Spot(
    val titleId: Long,
    val season: Int?,
    val episodeId: Long?,
)

/** Films waiting for your answer across your groups ("Openstaand", to do). */
data class Behind(
    val open: Int,
    /** Some of them, for posters. */
    val titleIds: List<Long>,
)

/** What the social module reads of ratings, comments, Openstaand and series progress. */
@Service
class SocialReads(
    private val db: DSLContext,
    private val feedback: Feedback,
    private val progress: SeriesProgress,
    private val films: FilmLists,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val watches: EpisodeWatches,
) {
    /** Per show [userId] follows (not stopped or archived): unseen episodes out in (since, today]. */
    fun newEpisodes(
        userId: Long,
        since: LocalDate,
    ): Map<Long, Int> {
        val shows = watches.showsOf(userId).toSet()
        if (shows.isEmpty()) return emptyMap()
        val today = progress.today()
        val facts = progress.facts(shows)
        return progress
            .of(listOf(userId), shows)
            .filterValues { it.progress.status !in PAUSED }
            .map { (key, person) ->
                val show = facts.getValue(key.second)
                val seen = Progresses.seenIds(show, person.viewing)
                key.second to
                    show.episodes.count { ep ->
                        !ep.special && ep.id !in seen &&
                            ep.airDate?.let { it.isAfter(since) && !it.isAfter(today) } == true
                    }
            }.filter { it.second > 0 }
            .toMap()
    }

    fun behind(
        userId: Long,
        posters: Int,
    ): Behind {
        val open =
            groups
                .groupsOf(userId)
                .mapNotNull { visibility.visibleGroup(userId, it.slug)?.takeIf { group -> group.moviesEnabled } }
                .flatMap {
                    films
                        .outstanding(it, userId)
                        .first.todo
                        .map { title -> title.titleId }
                }.distinct()
        return Behind(open.size, open.take(posters))
    }

    fun ratings(
        ids: Collection<Long>,
        viewer: Long?,
    ): Map<Long, RatingBrief> {
        if (ids.isEmpty()) return emptyMap()
        val records = db.selectFrom(RATING).where(RATING.ID.`in`(ids)).fetch()
        val owners = records.map { it.userId to it.titleId }.toSet()
        val versions =
            db
                .selectFrom(RATING)
                .where(DSL.row(RATING.USER_ID, RATING.TITLE_ID).`in`(owners.map { DSL.row(it.first, it.second) }))
                .fetch()
                .groupBy { Triple(it.userId, it.titleId, it.seasonId) }
        val replies = counts(COMMENT.RATING_ID, ids)
        val reactions = feedback.reactions(FeedbackTarget.RATING, ids, viewer)
        return records.associate { r ->
            val prev =
                versions[Triple(r.userId, r.titleId, r.seasonId)]
                    .orEmpty()
                    .filter { it.createdAt < r.createdAt }
                    .maxByOrNull { it.createdAt }
            r.id to
                RatingBrief(
                    r.id,
                    r.userId,
                    r.titleId,
                    r.score?.toDouble(),
                    r.review,
                    r.reviewSpoiler,
                    prev?.score?.toDouble(),
                    replies[r.id] ?: 0,
                    reactions[r.id].orEmpty(),
                    r.visibility,
                )
        }
    }

    fun comments(
        ids: Collection<Long>,
        viewer: Long?,
    ): Map<Long, CommentBrief> {
        if (ids.isEmpty()) return emptyMap()
        val replies = counts(COMMENT.PARENT_ID, ids)
        val reactions = feedback.reactions(FeedbackTarget.COMMENT, ids, viewer)
        return db
            .selectFrom(COMMENT)
            .where(COMMENT.ID.`in`(ids))
            .fetch()
            .associate { c ->
                val gone = c.deletedAt != null || c.hiddenAt != null
                c.id to
                    CommentBrief(
                        c.id,
                        c.authorId,
                        c.titleId,
                        c.bodyMd.takeUnless { gone },
                        c.spoiler,
                        c.parentId,
                        replies[c.id] ?: 0,
                        reactions[c.id].orEmpty(),
                    )
            }
    }

    /** What each reply answers ("jij: …"): the parent comment, else the review it was posted under. */
    fun answered(commentIds: Collection<Long>): Map<Long, String> {
        if (commentIds.isEmpty()) return emptyMap()
        val replies =
            db
                .select(COMMENT.ID, COMMENT.PARENT_ID, COMMENT.RATING_ID)
                .from(COMMENT)
                .where(COMMENT.ID.`in`(commentIds))
                .fetch()
        val parents =
            db
                .select(COMMENT.ID, COMMENT.BODY_MD)
                .from(COMMENT)
                .where(
                    COMMENT.ID.`in`(replies.mapNotNull { it.value2() }),
                    COMMENT.DELETED_AT.isNull,
                    COMMENT.HIDDEN_AT.isNull,
                ).fetchMap(COMMENT.ID, COMMENT.BODY_MD)
        val reviews =
            db
                .select(RATING.ID, RATING.REVIEW)
                .from(RATING)
                .where(RATING.ID.`in`(replies.mapNotNull { it.value3() }))
                .fetchMap(RATING.ID, RATING.REVIEW)
        return replies
            .mapNotNull { r ->
                val text = r.value2()?.let(parents::get) ?: r.value3()?.let(reviews::get)
                text?.takeIf { it.isNotBlank() }?.let { r.value1() to it }
            }.toMap()
    }

    /** The spots past [viewer]'s progress: an unseen episode, or a season not fully seen. No viewer = all of them. */
    fun gated(
        viewer: Long?,
        spots: Collection<Spot>,
    ): Set<Spot> {
        val shows = spots.filter { it.season != null || it.episodeId != null }.map { it.titleId }.toSet()
        if (shows.isEmpty()) return emptySet()
        val facts = progress.facts(shows)
        val people = viewer?.let { progress.of(listOf(it), shows).mapKeys { (key, _) -> key.second } }.orEmpty()
        val today = progress.today()
        val seen =
            shows.associateWith { id ->
                people[id]?.let { Progresses.seenIds(facts.getValue(id), it.viewing) }.orEmpty()
            }
        return spots
            .filter { spot ->
                val mine = seen[spot.titleId] ?: return@filter false
                when {
                    spot.episodeId != null -> {
                        spot.episodeId !in mine
                    }

                    else -> {
                        facts.getValue(spot.titleId).episodes.any {
                            it.season == spot.season && it.id !in mine &&
                                it.airDate?.let { d -> !d.isAfter(today) } == true
                        }
                    }
                }
            }.toSet()
    }

    private fun counts(
        on: TableField<CommentRecord, Long?>,
        ids: Collection<Long>,
    ): Map<Long, Int> =
        db
            .select(on, DSL.count())
            .from(COMMENT)
            .where(on.`in`(ids), COMMENT.DELETED_AT.isNull, COMMENT.HIDDEN_AT.isNull)
            .groupBy(on)
            .fetch()
            .associate { requireNotNull(it.value1()) to it.value2() }

    private companion object {
        val PAUSED = setOf(ShowStatus.STOPPED, ShowStatus.ARCHIVED)
    }
}
