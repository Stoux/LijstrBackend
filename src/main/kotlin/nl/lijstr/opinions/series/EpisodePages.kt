package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.calculation.EpisodeVote
import nl.lijstr.opinions.calculation.SeasonScores
import nl.lijstr.opinions.write.MyRating
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.watching.calculation.Progresses
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class EpisodeInfo(
    val id: Long,
    val s: Int,
    val e: Int,
    val name: String?,
    val overview: String?,
    val airDate: LocalDate?,
    val airAt: OffsetDateTime?,
    val runtime: Int?,
    val still: String?,
    val imdb: Double?,
    val votes: Int?,
    val tmdb: Double? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class EpisodeCell(
    val e: Int,
    val seen: Boolean,
    val s: Double?,
    val t: Int?,
    val reactions: List<String>,
    val comment: Boolean,
    /** Their latest note on the episode ("Fleur: …"), cut short; the thread has the rest. */
    val note: EpisodeNote? = null,
)

data class EpisodeNote(
    val commentId: Long,
    val text: String,
    val spoiler: Boolean,
)

/** How much of a note a cell carries. */
private const val NOTE_MAX = 140

data class PersonEpisodes(
    val u: Long,
    val rows: List<EpisodeCell>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Tally(
    val e: Int,
    val up: Int,
    val down: Int,
    val avg: Double?,
    val n: Int,
    val split: Boolean,
    val top: List<ReactionCount>,
)

data class ReactionCount(
    val emoji: String,
    val count: Int,
)

data class SeasonReview(
    val user: UserRef,
    val rating: MyRating,
)

data class SeasonPage(
    val season: SeasonSummary,
    val episodes: List<EpisodeInfo>,
    val people: List<UserRef>,
    val cells: List<PersonEpisodes>,
    val tally: List<Tally>,
    val reviews: List<SeasonReview>,
    val mine: List<EpisodeCell>?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class EpisodePerson(
    val user: UserRef,
    val seen: Boolean,
    val s: Double?,
    val t: Int?,
    val reactions: List<String>,
    val comments: Int,
)

data class EpisodePage(
    val showId: Long,
    val episode: EpisodeInfo,
    val people: List<EpisodePerson>,
    val tally: Tally,
    val mine: EpisodeCell?,
)

/**
 * Season and episode pages: per person per episode seen / number / thumb / reactions / comment.
 * Spoiler gating is the client's: it gets what the viewer may see and hides what they haven't seen.
 */
@Service
class EpisodePages(
    private val db: DSLContext,
    private val shows: ShowCatalogReads,
    private val pages: ShowPages,
    private val progress: SeriesProgress,
    private val opinions: EpisodeOpinions,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
) {
    fun season(
        viewer: Long?,
        titleId: Long,
        n: Int,
        slug: String?,
    ): SeasonPage {
        val season = pages.seasons(titleId).firstOrNull { it.n == n } ?: throw ApiException(ErrorCode.NOT_FOUND)
        val episodes = shows.episodes(titleId).filter { it.season == n }
        val group = pages.groupFor(viewer, titleId, slug)
        val people = people(viewer, group)
        val grid = grid(people + setOfNotNull(viewer), titleId, episodes.map { it.id }, group?.member == true)
        val others = people - setOfNotNull(viewer)
        // You're one of them, like on the show page; the tally is what the others thought.
        val shown = if (group == null) setOfNotNull(viewer) else people
        val reviews =
            seasonReviews(
                shown,
                titleId,
                shows.seasons(titleId).firstOrNull { it.number == n }?.id,
                group?.member == true,
            )
        return SeasonPage(
            season = season,
            episodes = episodes.map { it.info() },
            people = users.refs(shown),
            cells = shown.sorted().map { u -> PersonEpisodes(u, episodes.map { grid.cell(u, it) }) },
            tally = episodes.map { tally(it, others, grid) },
            reviews = reviews,
            mine = viewer?.let { v -> episodes.map { grid.cell(v, it) } },
        )
    }

    fun episode(
        viewer: Long?,
        episodeId: Long,
        slug: String?,
    ): EpisodePage {
        val episode = shows.episode(episodeId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val group = pages.groupFor(viewer, episode.titleId, slug)
        val people = people(viewer, group)
        val grid = grid(people + setOfNotNull(viewer), episode.titleId, listOf(episodeId), group?.member == true)
        val others = people - setOfNotNull(viewer)
        val shown = if (group == null) setOfNotNull(viewer) else people
        val refs = users.refs(shown).associateBy { it.id }
        return EpisodePage(
            showId = episode.titleId,
            episode = episode.info(),
            people =
                shown.mapNotNull { u ->
                    val cell = grid.cell(u, episode)
                    refs[u]
                        ?.takeIf {
                            u == viewer || cell.seen || cell.s != null || cell.t != null ||
                                cell.reactions.isNotEmpty()
                        }?.let {
                            EpisodePerson(
                                it,
                                cell.seen,
                                cell.s,
                                cell.t,
                                cell.reactions,
                                grid.comments[u to episodeId] ?: 0,
                            )
                        }
                },
            tally = tally(episode, others, grid),
            mine = viewer?.let { grid.cell(it, episode) },
        )
    }

    private fun people(
        viewer: Long?,
        group: ViewedGroup?,
    ): Set<Long> = group?.let { visibility.historyOwners(viewer, ContentKind.SHOWS, it.ref.id) }.orEmpty()

    private fun grid(
        people: Set<Long>,
        titleId: Long,
        episodeIds: List<Long>,
        member: Boolean,
    ): Grid {
        val facts = progress.facts(listOf(titleId)).getValue(titleId)
        val seen = progress.of(people, listOf(titleId)).mapValues { (_, p) -> Progresses.seenIds(facts, p.viewing) }
        val marks = opinions.marks(people, episodeIds).associateBy { it.userId to it.episodeId }
        val reactions = opinions.reactions(people, episodeIds)
        val comments =
            if (people.isEmpty() || episodeIds.isEmpty()) {
                emptyMap()
            } else {
                db
                    .select(COMMENT.AUTHOR_ID, COMMENT.EPISODE_ID, DSL.count())
                    .from(COMMENT)
                    .where(
                        COMMENT.EPISODE_ID.`in`(episodeIds),
                        COMMENT.AUTHOR_ID.`in`(people),
                        COMMENT.DELETED_AT.isNull,
                    ).and(if (member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
                    .groupBy(COMMENT.AUTHOR_ID, COMMENT.EPISODE_ID)
                    .fetch()
                    .associate { (it.value1() to it.value2()) to it.value3() }
            }
        return Grid(titleId, seen, marks, reactions, comments, notes(people, episodeIds, member))
    }

    /** Per (person, episode): their newest top-level comment that still reads. */
    private fun notes(
        people: Set<Long>,
        episodeIds: List<Long>,
        member: Boolean,
    ): Map<Pair<Long, Long>, EpisodeNote> {
        if (people.isEmpty() || episodeIds.isEmpty()) return emptyMap()
        return db
            .select(COMMENT.ID, COMMENT.AUTHOR_ID, COMMENT.EPISODE_ID, COMMENT.BODY_MD, COMMENT.SPOILER)
            .from(COMMENT)
            .where(
                COMMENT.EPISODE_ID.`in`(episodeIds),
                COMMENT.AUTHOR_ID.`in`(people),
                COMMENT.PARENT_ID.isNull,
                COMMENT.DELETED_AT.isNull,
                COMMENT.HIDDEN_AT.isNull,
            ).and(if (member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
            .orderBy(COMMENT.CREATED_AT.desc(), COMMENT.ID.desc())
            .fetch()
            .groupBy { it.value2() to it.value3() }
            .mapValues { (_, rows) ->
                rows.first().let { EpisodeNote(it.value1(), it.value4().take(NOTE_MAX), it.value5()) }
            }
    }

    private fun tally(
        episode: EpisodeRow,
        people: Set<Long>,
        grid: Grid,
    ): Tally {
        val cells = people.map { grid.cell(it, episode) }
        val tally =
            SeasonScores.tally(
                cells.filter { it.s != null || it.t != null }.map { EpisodeVote(it.s, it.t) },
                cells.flatMap { it.reactions },
            )
        return Tally(
            episode.number,
            tally.up,
            tally.down,
            tally.average?.value,
            tally.average?.n ?: 0,
            tally.split,
            tally.top.map { ReactionCount(it.first, it.second) },
        )
    }

    private fun seasonReviews(
        people: Set<Long>,
        titleId: Long,
        seasonId: Long?,
        member: Boolean,
    ): List<SeasonReview> {
        if (people.isEmpty() || seasonId == null) return emptyList()
        val refs = users.refs(people).associateBy { it.id }
        return db
            .selectFrom(RATING)
            .where(
                RATING.TITLE_ID.eq(titleId),
                RATING.SEASON_ID.eq(seasonId),
                RATING.LATEST.isTrue,
                RATING.USER_ID.`in`(people),
            ).and(if (member) DSL.noCondition() else RATING.VISIBILITY.eq("public"))
            .fetch()
            .mapNotNull { r ->
                refs[r.userId]?.let {
                    SeasonReview(
                        it,
                        MyRating(r.id, r.score?.toDouble(), r.review, r.reviewSpoiler, r.visibility, r.createdAt),
                    )
                }
            }
    }

    private fun EpisodeRow.info() =
        EpisodeInfo(id, season, number, name, overview, airDate, airAt, runtime, still, imdb, votes, tmdb)

    private class Grid(
        val titleId: Long,
        val seen: Map<Pair<Long, Long>, Set<Long>>,
        val marks: Map<Pair<Long, Long>, EpisodeMark>,
        val reactions: Map<Pair<Long, Long>, List<String>>,
        val comments: Map<Pair<Long, Long>, Int>,
        val notes: Map<Pair<Long, Long>, EpisodeNote>,
    ) {
        fun cell(
            user: Long,
            episode: EpisodeRow,
        ): EpisodeCell {
            val mark = marks[user to episode.id]
            return EpisodeCell(
                episode.number,
                episode.id in seen[user to titleId].orEmpty(),
                mark?.score,
                mark?.thumb,
                reactions[user to episode.id].orEmpty(),
                (comments[user to episode.id] ?: 0) > 0,
                notes[user to episode.id],
            )
        }
    }
}
