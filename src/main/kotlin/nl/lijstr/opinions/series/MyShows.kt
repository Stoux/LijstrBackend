package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.write.ImportHint
import nl.lijstr.opinions.write.ImportHints
import nl.lijstr.opinions.write.MyRating
import nl.lijstr.opinions.write.OpinionStore
import nl.lijstr.opinions.write.RatingVersion
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Ep
import nl.lijstr.watching.calculation.Progress
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.SeasonStateKind
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Viewing
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SeasonStateView(
    val n: Int,
    val state: SeasonStateKind,
    val upto: Int?,
)

data class SeasonRating(
    val n: Int,
    val rating: MyRating,
    val earlier: List<RatingVersion>,
)

data class RunView(
    val id: Long,
    val startedAt: OffsetDateTime,
    val progress: Progress,
)

/** Your own side of a show. Writes add an undo token where they can be taken back. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MyShow(
    val titleId: Long,
    val a: Answer,
    val w: Boolean,
    /** Your own status when you set one, else derived (see `progress.status`). */
    val status: ShowStatus?,
    val statusSet: Boolean,
    val includeSpecials: Boolean,
    val progress: Progress,
    val seasonStates: List<SeasonStateView>,
    val rating: MyRating?,
    val earlier: List<RatingVersion>,
    val seasonRatings: List<SeasonRating>,
    val run: RunView?,
    val upNext: Ep?,
    /** Until you score the show: the imported line as one card ("In 2014: t/m S3 · ++"). */
    val hint: ImportHint? = null,
    val undo: String? = null,
)

@Component
class MyShows(
    private val catalog: ShowCatalogReads,
    private val progress: SeriesProgress,
    private val store: OpinionStore,
    private val watches: EpisodeWatches,
    private val hints: ImportHints,
) {
    fun of(
        userId: Long,
        titleId: Long,
    ): MyShow {
        val person =
            progress.of(listOf(userId), listOf(titleId))[userId to titleId] ?: throw ApiException(ErrorCode.NOT_FOUND)
        val ratings = store.ratings(userId, titleId)
        val latest = ratings.firstOrNull { it.latest }
        val seasons = catalog.seasons(titleId)
        val run = watches.activeRuns(listOf(userId), listOf(titleId))[userId to titleId]
        val runView =
            run?.let {
                val runWatches = watches.ofRun(it.id)
                val viewing =
                    Viewing(
                        runWatches.episodes,
                        statusSet = ShowStatus.WATCHING,
                        lastAt = runWatches.lastAt,
                        includeSpecials = person.viewing.includeSpecials,
                    )
                RunView(
                    it.id,
                    it.startedAt,
                    Progresses.of(progress.facts(listOf(titleId)).getValue(titleId), viewing, progress.today()),
                )
            }
        return MyShow(
            titleId = titleId,
            a = person.answer,
            w = person.wantToSee,
            status = person.progress.status,
            statusSet = person.progress.statusSet,
            includeSpecials = person.viewing.includeSpecials,
            progress = person.progress,
            seasonStates = person.states.map { SeasonStateView(it.season, it.kind, it.upto) },
            rating = latest?.mine(),
            earlier = ratings.filter { !it.latest }.map { it.version() },
            seasonRatings =
                seasons.mapNotNull { season ->
                    val versions = store.ratings(userId, titleId, season.id)
                    versions.firstOrNull { it.latest }?.let {
                        SeasonRating(
                            season.number,
                            it.mine(),
                            versions
                                .filter { v ->
                                    !v.latest
                                }.map { v -> v.version() },
                        )
                    }
                },
            run = runView,
            upNext = runView?.progress?.next ?: person.progress.next,
            hint = if (latest?.score == null) hints.of(userId, listOf(titleId))[titleId] else null,
        )
    }

    private fun RatingRecord.mine() = MyRating(id, score?.toDouble(), review, reviewSpoiler, visibility, createdAt)

    private fun RatingRecord.version() = RatingVersion(id, score?.toDouble(), review, createdAt, supersededAt)
}
