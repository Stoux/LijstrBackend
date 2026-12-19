package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.NetworkRef
import nl.lijstr.catalog.TitleMerges
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.lists.TitleListEntry
import nl.lijstr.lists.TitleLists
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.calculation.SeasonScores
import nl.lijstr.opinions.comment.Feedback
import nl.lijstr.opinions.comment.FeedbackTarget
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.requireLive
import nl.lijstr.opinions.title.ListEntry
import nl.lijstr.opinions.title.TitleMeta
import nl.lijstr.opinions.title.Totals
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.watching.calculation.Progress
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SeasonSummary(
    val n: Int,
    val name: String?,
    val airDate: LocalDate?,
    val episodes: Int,
    val aired: Int,
    val poster: String?,
    /** Vote-weighted mean of the season's episodes on IMDb. */
    val imdb: Double?,
    /** TMDB's own season score. */
    val tmdb: Double? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class HeatCell(
    val n: Int,
    val score: Double?,
    /** 0 none, 1 explicit, 2 calculated, 3 tentative, 4 thumbs. */
    val k: Int,
    val seenPct: Int,
    val review: Boolean,
)

/** One row of "Wie vond wat"; `u` null = the IMDb row. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class HeatRow(
    val u: Long?,
    val cells: List<HeatCell>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ShowPerson(
    val user: UserRef,
    val a: Answer,
    val w: Boolean,
    val s: Double?,
    val sx: Boolean,
    val review: String?,
    val spoiler: Boolean,
    val at: OffsetDateTime?,
    val progress: Progress,
    val replies: Int,
    val lastReplyAt: OffsetDateTime?,
    /** Their season scores and reviews ("Meningen"); replies via the thread API with `on` + `season`. */
    val seasons: List<PersonSeason>,
    /** Their series rating, to react on. */
    val ratingId: Long? = null,
    val editedAt: OffsetDateTime? = null,
    val reactions: List<Reaction> = emptyList(),
    /** `public` / `members`, for the admin's switch. */
    val visibility: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PersonSeason(
    val n: Int,
    val s: Double?,
    val review: String?,
    val spoiler: Boolean,
    val at: OffsetDateTime,
    val replies: Int,
    val ratingId: Long,
    val editedAt: OffsetDateTime?,
    val reactions: List<Reaction>,
    val visibility: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ShowDetail(
    val title: TitleMeta,
    /** returning, ended or canceled. */
    val status: String?,
    val anthology: Boolean,
    /** aired, or the name of the TMDB episode group in use. */
    val order: String,
    val networks: List<NetworkRef>,
    val group: GroupRef?,
    val lists: List<ListEntry>,
    /** Your own and your groups' lists (Lijsten) with whether this show is on them; empty when logged out. */
    val myLists: List<TitleListEntry>,
    val seasons: List<SeasonSummary>,
    val heat: List<HeatRow>,
    val people: List<ShowPerson>,
    /** The others in the group: no answer, nothing seen. */
    val notFilled: List<UserRef>,
    val totals: Totals,
    val me: MyShow?,
)

/** The show page: catalog block, seasons, the people × season heatmap with an IMDb row, everyone's take. */
@Service
class ShowPages(
    private val db: DSLContext,
    private val catalog: Catalog,
    private val shows: ShowCatalogReads,
    private val progress: SeriesProgress,
    private val scoring: ShowScoring,
    private val myShows: MyShows,
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val groups: UserGroupsLookup,
    private val users: UserDirectory,
    private val feedback: Feedback,
    private val merges: TitleMerges,
    private val userLists: TitleLists,
) {
    fun show(
        viewer: Long?,
        titleId: Long,
        slug: String?,
    ): ShowDetail {
        merges.requireLive(titleId)
        val detail =
            catalog.detail(titleId, users.langFor(viewer))?.takeIf { it.card.kind.db == "show" }
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        val info = shows.info(listOf(titleId)).getValue(titleId)
        val group = groupFor(viewer, titleId, slug)
        val listed = viewer?.let(groups::groupsOf) ?: listOfNotNull(group?.ref)
        val entries = groupLists.entries(titleId, listed.map { it.id })
        val people = group?.let { visibility.historyOwners(viewer, ContentKind.SHOWS, it.ref.id) }.orEmpty()
        // You're one of them, also without a group: your card, bars and earlier score come from here.
        val shown = if (group == null) setOfNotNull(viewer) else people
        val persons = progress.of(shown, listOf(titleId))
        val facts = progress.facts(listOf(titleId))
        val scores = scoring.of(shown + setOfNotNull(viewer), facts, progress.today())
        val readable = { u: Long, v: String -> group?.member == true || v == "public" || u == viewer }
        val showPeople = showPeople(titleId, shown, persons, scores, viewer, group?.member == true, readable)
        val mine = viewer?.let { myShows.of(it, titleId) }
        val seriesScores = people.mapNotNull { scores[it to titleId]?.series?.value }
        val avg = Scores.average(seriesScores)
        return ShowDetail(
            title = TitleMeta.of(detail),
            status = info.status,
            anthology = info.anthology,
            order = info.order,
            networks = detail.networks,
            group = group?.ref,
            lists = listed.map { ListEntry(it, it.id in entries, entries[it.id]?.addedBy, entries[it.id]?.addedAt) },
            myLists = viewer?.let { userLists.forTitle(it, titleId) }.orEmpty(),
            seasons = seasons(titleId, users.langFor(viewer)),
            heat = heat(titleId, shown, persons, scores, readable),
            people = showPeople,
            notFilled =
                group
                    ?.let { visibility.visibleOwners(viewer, ContentKind.SHOWS, it.ref.id) }
                    .orEmpty()
                    .let { users.refs(it - showPeople.map { p -> p.user.id }.toSet() - setOfNotNull(viewer)) }
                    .sortedBy { it.displayName.lowercase() },
            totals =
                Totals(
                    mine?.let {
                        scores[viewer to titleId]?.series?.value
                    },
                    avg?.value,
                    avg?.n ?: 0,
                    detail.imdb?.rating?.toDouble(),
                ),
            me = mine,
        )
    }

    fun seasons(
        titleId: Long,
        lang: Lang = Lang.NL,
    ): List<SeasonSummary> {
        val today = progress.today()
        val episodes = shows.episodes(titleId, lang).groupBy { it.season }
        return shows.seasons(titleId, lang).map { season ->
            val eps = episodes[season.number].orEmpty()
            SeasonSummary(
                n = season.number,
                name = season.name,
                airDate = season.airDate,
                episodes = maxOf(eps.size, season.episodeCount ?: 0),
                aired = eps.count { it.airDate?.let { d -> !d.isAfter(today) } ?: false },
                poster = season.poster,
                imdb =
                    SeasonScores.imdbSeason(
                        eps.mapNotNull { e ->
                            e.imdb?.let { r -> e.votes?.let { v -> r to v } }
                        },
                    ),
                tmdb = season.tmdb,
            )
        }
    }

    fun groupFor(
        viewer: Long?,
        titleId: Long,
        slug: String?,
    ): ViewedGroup? {
        if (slug != null) return visibility.visibleGroup(viewer, slug) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val mine = viewer?.let(groups::groupsOf).orEmpty()
        val on = groupLists.entries(titleId, mine.map { it.id }).keys
        val pick = mine.firstOrNull { it.id in on } ?: mine.firstOrNull()
        return pick?.let { visibility.visibleGroup(viewer, it.slug) }
    }

    private fun heat(
        titleId: Long,
        people: Set<Long>,
        persons: Map<Pair<Long, Long>, PersonShow>,
        scores: Map<Pair<Long, Long>, PersonScores>,
        readable: (Long, String) -> Boolean,
    ): List<HeatRow> {
        val rows =
            people.sorted().mapNotNull { u ->
                val person = persons[u to titleId] ?: return@mapNotNull null
                val score = scores.getValue(u to titleId)
                if (!person.tracked && score.seriesRating == null) return@mapNotNull null
                HeatRow(
                    u,
                    score.seasons.toSortedMap().map { (n, s) ->
                        val review =
                            score.seasonRatings[n]?.let { it.review != null && readable(u, it.visibility) } ?: false
                        HeatCell(n, s.value, s.kind.ordinal, person.seasonPct[n] ?: 0, review)
                    },
                )
            }
        val imdb = seasons(titleId).filter { it.n > 0 && it.imdb != null }.map { HeatCell(it.n, it.imdb, 1, 0, false) }
        return rows + HeatRow(null, imdb)
    }

    private fun showPeople(
        titleId: Long,
        shown: Set<Long>,
        persons: Map<Pair<Long, Long>, PersonShow>,
        scores: Map<Pair<Long, Long>, PersonScores>,
        viewer: Long?,
        member: Boolean,
        readable: (Long, String) -> Boolean,
    ): List<ShowPerson> {
        val threads = threads(titleId, shown, member)
        val seasonNumbers = shows.seasonNumbers(listOf(titleId)).mapValues { it.value.second }
        val refs = users.refs(shown).associateBy { it.id }
        val ratingIds =
            shown.flatMap { u ->
                scores[u to titleId]
                    ?.let {
                        listOfNotNull(it.seriesRating) +
                            it.seasonRatings.values
                    }.orEmpty()
            }
        val reactions = feedback.reactions(FeedbackTarget.RATING, ratingIds.map { it.id }, viewer)
        return shown
            .mapNotNull { u ->
                val person = persons[u to titleId] ?: return@mapNotNull null
                val score = scores.getValue(u to titleId)
                if (!person.tracked && score.seriesRating == null) return@mapNotNull null
                val rating = score.seriesRating
                val seasonReviews =
                    score.seasonRatings.toSortedMap().map { (n, r) ->
                        val thread = threads[u to seasonNumbers.entries.firstOrNull { it.value == n }?.key]
                        r.personSeason(n, thread?.first ?: 0, reactions[r.id].orEmpty(), readable(u, r.visibility))
                    }
                ShowPerson(
                    user = refs[u] ?: return@mapNotNull null,
                    a = person.answer,
                    w = person.wantToSee,
                    s = score.series.value,
                    sx = rating?.score != null,
                    review = rating?.review?.takeIf { readable(u, rating.visibility) },
                    spoiler = rating?.reviewSpoiler ?: false,
                    at = rating?.createdAt ?: person.progress.lastAt,
                    progress = person.progress,
                    replies = threads[u to null]?.first ?: 0,
                    lastReplyAt = threads[u to null]?.second,
                    seasons = seasonReviews,
                    ratingId = rating?.id,
                    editedAt = rating?.editedAt,
                    reactions = rating?.let { reactions[it.id] }.orEmpty(),
                    visibility = rating?.visibility,
                )
            }.sortedWith(
                compareBy({
                    it.s == null
                }, { -(it.s ?: 0.0) }, { -it.progress.seen }, { it.user.displayName.lowercase() }),
            )
    }

    /** A season rating on Meningen; the review only when the viewer may read it. */
    private fun RatingRecord.personSeason(
        n: Int,
        replies: Int,
        reactions: List<Reaction>,
        readable: Boolean,
    ) = PersonSeason(
        n,
        score?.toDouble(),
        review?.takeIf { readable },
        reviewSpoiler,
        createdAt,
        replies,
        id,
        editedAt,
        reactions,
        visibility,
    )

    private fun threads(
        titleId: Long,
        people: Set<Long>,
        member: Boolean,
    ): Map<Pair<Long, Long?>, Pair<Int, OffsetDateTime>> =
        if (people.isEmpty()) {
            emptyMap()
        } else {
            // Per person and season id (null = their series entry).
            db
                .select(COMMENT.ON_USER_ID, COMMENT.SEASON_ID, DSL.count(), DSL.max(COMMENT.CREATED_AT))
                .from(COMMENT)
                .where(COMMENT.TITLE_ID.eq(titleId), COMMENT.ON_USER_ID.`in`(people), COMMENT.DELETED_AT.isNull)
                .and(if (member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
                .groupBy(COMMENT.ON_USER_ID, COMMENT.SEASON_ID)
                .fetch()
                .associate { (it.value1() to it.value2()) to (it.value3() to it.value4()) }
        }
}
