package nl.lijstr.stats.calculation

import nl.lijstr.opinions.calculation.SeasonScores
import nl.lijstr.watching.calculation.EpisodeRef
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.SeasonState
import nl.lijstr.watching.calculation.SeasonStateKind
import nl.lijstr.watching.calculation.ShowFacts
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Viewing
import java.time.LocalDate
import java.time.ZoneOffset

/** A latest show-level or season rating; [season] is the aired season number, null = series. */
data class ShowRating(
    val userId: Long,
    val titleId: Long,
    val season: Int?,
    val score: Double?,
    val review: Boolean,
    val date: LocalDate,
)

data class EpisodeMark(
    val userId: Long,
    val titleId: Long,
    val episodeId: Long,
    val score: Double?,
    val thumb: Int?,
    val date: LocalDate,
)

data class SeasonStateRow(
    val userId: Long,
    val titleId: Long,
    val season: Int,
    val state: String,
    val upto: Int?,
    val date: LocalDate,
)

data class ShowState(
    val userId: Long,
    val titleId: Long,
    val status: String?,
    val includeSpecials: Boolean?,
    val date: LocalDate,
)

/** One person's opinions and viewing of one show, with the show's episodes in effective order. */
data class ShowInput(
    val userId: Long,
    val titleId: Long,
    val episodes: List<EpisodeRef>,
    val running: Boolean,
    val ratings: List<ShowRating>,
    val marks: List<EpisodeMark>,
    val states: List<SeasonStateRow>,
    val state: ShowState?,
    val watches: List<WatchFact>,
)

/**
 * A show as stats sees it: its series score (explicit, else calculated from the seasons, via the
 * opinions maths) and its status (via the watching maths).
 */
object ShowSummaries {
    fun score(
        input: ShowInput,
        today: LocalDate,
    ): ScoreFact? {
        val bySeason = input.episodes.associate { it.id to it.season }
        val aired =
            input.episodes
                .filter {
                    it.season > 0 && it.airDate?.let { d ->
                        !d.isAfter(today)
                    } == true
                }.groupingBy { it.season }
                .eachCount()
        val seasonRatings = input.ratings.filter { it.season != null }.associateBy { it.season!! }
        val marks = input.marks.groupBy { bySeason[it.episodeId] }
        val seasons =
            aired.map { (n, count) ->
                val ms = marks[n].orEmpty()
                SeasonScores.season(
                    seasonRatings[n]?.score,
                    ms.mapNotNull { it.score },
                    count,
                    ms.count { it.thumb == 1 },
                    ms.count {
                        it.thumb ==
                            -1
                    },
                )
            }
        val series = input.ratings.firstOrNull { it.season == null }
        // A score always comes from a rating or a mark, so there's a date whenever there's a value.
        val date = (input.ratings.map { it.date } + input.marks.map { it.date }).maxOrNull()
        return SeasonScores.series(series?.score, seasons).value?.let { value ->
            date?.let { ScoreFact(input.userId, input.titleId, true, value, it, series?.review == true) }
        }
    }

    fun outcome(
        input: ShowInput,
        today: LocalDate,
    ): ShowOutcome? {
        val dated = input.watches.mapNotNull { it.date }
        if (input.watches.isEmpty() && input.states.isEmpty() && input.state?.status == null) return null
        val lastAt =
            (
                dated + input.states.map { it.date } +
                    listOfNotNull(input.state?.date?.takeIf { input.state.status != null })
            ).maxOrNull()
        val viewing =
            Viewing(
                watched = input.watches.mapNotNull { it.episodeId }.toSet(),
                states = input.states.map { SeasonState(it.season, SeasonStateKind.of(it.state), it.upto) },
                statusSet = ShowStatus.of(input.state?.status),
                lastAt = lastAt?.atStartOfDay()?.atOffset(ZoneOffset.UTC),
                includeSpecials = input.state?.includeSpecials == true,
            )
        val facts = ShowFacts(input.episodes, input.running)
        val progress = Progresses.of(facts, viewing, today)
        val main = input.episodes.filter { it.season > 0 && it.airDate?.let { d -> !d.isAfter(today) } == true }
        return ShowOutcome(
            userId = input.userId,
            titleId = input.titleId,
            finished = progress.status == ShowStatus.FINISHED,
            stopped = progress.status == ShowStatus.STOPPED,
            firstAt = dated.minOrNull(),
            lastAt = lastAt,
            progress = progress.text,
            seasons = main.map { it.season }.distinct().size,
            episodes = main.size,
        )
    }
}
