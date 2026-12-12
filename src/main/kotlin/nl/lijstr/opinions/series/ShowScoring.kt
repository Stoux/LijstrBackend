package nl.lijstr.opinions.series

import nl.lijstr.opinions.calculation.SeasonScore
import nl.lijstr.opinions.calculation.SeasonScores
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.watching.calculation.ShowFacts
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.LocalDate

/** One person's scores on one show: per main season and for the whole series. */
data class PersonScores(
    val series: SeasonScore,
    val seasons: Map<Int, SeasonScore>,
    val seriesRating: RatingRecord?,
    val seasonRatings: Map<Int, RatingRecord>,
)

/** Season and series scores from explicit ratings and episode numbers / thumbs (calculations.md §5). */
@Component
class ShowScoring(
    private val db: DSLContext,
    private val catalog: ShowCatalogReads,
    private val opinions: EpisodeOpinions,
) {
    fun of(
        userIds: Collection<Long>,
        facts: Map<Long, ShowFacts>,
        today: LocalDate,
    ): Map<Pair<Long, Long>, PersonScores> {
        if (userIds.isEmpty() || facts.isEmpty()) return emptyMap()
        val seasonNumbers = catalog.seasonNumbers(facts.keys)
        val ratings = latestRatings(userIds, facts.keys)
        val episodes = facts.flatMap { (title, show) -> show.episodes.map { it.id to (title to it.season) } }.toMap()
        val marks =
            opinions
                .marks(
                    userIds,
                    episodes.keys,
                ).groupBy { it.userId to episodes.getValue(it.episodeId).first }
        return userIds
            .flatMap { u -> facts.keys.map { u to it } }
            .associateWith { key ->
                val show = facts.getValue(key.second)
                val mine = ratings[key].orEmpty()
                val seriesRating = mine.firstOrNull { it.seasonId == null }
                val seasonRatings =
                    mine.filter { it.seasonId != null }.associateBy { seasonNumbers[it.seasonId]?.second ?: -1 }
                val bySeason = marks[key].orEmpty().groupBy { episodes.getValue(it.episodeId).second }
                val aired =
                    show.episodes
                        .filter {
                            it.airDate?.let { d ->
                                !d.isAfter(today)
                            } ?: false
                        }.groupingBy { it.season }
                        .eachCount()
                val seasons =
                    aired.keys.filter { it > 0 }.associateWith { n ->
                        val seasonMarks = bySeason[n].orEmpty()
                        SeasonScores.season(
                            explicit = seasonRatings[n]?.score?.toDouble(),
                            episodeScores = seasonMarks.mapNotNull { it.score },
                            aired = aired.getValue(n),
                            up = seasonMarks.count { it.thumb == 1 },
                            down = seasonMarks.count { it.thumb == -1 },
                        )
                    }
                PersonScores(
                    SeasonScores.series(seriesRating?.score?.toDouble(), seasons.values),
                    seasons,
                    seriesRating,
                    seasonRatings,
                )
            }
    }

    private fun latestRatings(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, List<RatingRecord>> =
        db
            .selectFrom(RATING)
            .where(
                RATING.USER_ID.`in`(userIds),
                RATING.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())),
                RATING.LATEST.isTrue,
            ).fetch()
            .groupBy { it.userId to it.titleId }
}
