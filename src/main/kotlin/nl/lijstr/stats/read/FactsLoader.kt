package nl.lijstr.stats.read

import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.stats.calculation.ScoreFact
import nl.lijstr.stats.calculation.ShowInput
import nl.lijstr.stats.calculation.ShowOutcome
import nl.lijstr.stats.calculation.ShowSummaries
import nl.lijstr.stats.calculation.TitleFacts
import nl.lijstr.stats.calculation.WatchFact
import nl.lijstr.watching.calculation.EpisodeRef
import org.springframework.stereotype.Component
import java.time.LocalDate

/** Everything about one person stats needs, all-time. */
data class UserData(
    val watches: List<WatchFact>,
    /** Latest film scores and series scores. */
    val scores: List<ScoreFact>,
    val shows: List<ShowOutcome>,
)

/** A title as stats cards show it. */
data class TitleCard(
    val id: Long,
    @field:Schema(allowableValues = ["movie", "show"]) val kind: String,
    val title: String,
    val subtitle: String?,
    val poster: String?,
    val year: Int?,
)

data class TitleInfo(
    val facts: Map<Long, TitleFacts>,
    val cards: Map<Long, TitleCard>,
    val genreNames: Map<Int, String>,
)

@Component
class FactsLoader(
    private val reads: StatsReads,
    private val shows: ShowCatalog,
    private val catalog: Catalog,
) {
    fun load(
        userIds: Collection<Long>,
        today: LocalDate,
    ): Map<Long, UserData> {
        if (userIds.isEmpty()) return emptyMap()
        val watches = reads.watches(userIds).groupBy { it.userId }
        val films = reads.filmScores(userIds).groupBy { it.userId }
        val ratings = reads.showRatings(userIds).groupBy { it.userId to it.titleId }
        val marks = reads.episodeMarks(userIds).groupBy { it.userId to it.titleId }
        val states = reads.seasonStates(userIds).groupBy { it.userId to it.titleId }
        val showStates = reads.showStates(userIds).associateBy { it.userId to it.titleId }
        val showWatches =
            watches.values
                .flatten()
                .filter { it.show }
                .groupBy { it.userId to it.titleId }
        val keys = ratings.keys + marks.keys + states.keys + showStates.keys + showWatches.keys
        val showIds = keys.map { it.second }.toSet()
        val episodes =
            shows.episodeSkeletons(showIds).mapValues { (_, eps) ->
                eps.map { EpisodeRef(it.id, it.s, it.e, it.airDate) }
            }
        val running = reads.running(showIds)
        val perShow =
            keys
                .map { key ->
                    val input =
                        ShowInput(
                            userId = key.first,
                            titleId = key.second,
                            episodes = episodes[key.second].orEmpty(),
                            running = running[key.second] == true,
                            ratings = ratings[key].orEmpty(),
                            marks = marks[key].orEmpty(),
                            states = states[key].orEmpty(),
                            state = showStates[key],
                            watches = showWatches[key].orEmpty(),
                        )
                    key.first to (ShowSummaries.score(input, today) to ShowSummaries.outcome(input, today))
                }.groupBy({ it.first }, { it.second })
        return userIds.associateWith { u ->
            val showFacts = perShow[u].orEmpty()
            UserData(
                watches = watches[u].orEmpty(),
                scores = films[u].orEmpty() + showFacts.mapNotNull { it.first },
                shows = showFacts.mapNotNull { it.second },
            )
        }
    }

    /** Catalog facts and cards for these titles. */
    fun titles(ids: Collection<Long>): TitleInfo {
        if (ids.isEmpty()) return TitleInfo(emptyMap(), emptyMap(), emptyMap())
        val meta = catalog.listMeta(ids.toSet(), Lang.NL)
        return TitleInfo(
            facts = meta.titles.mapValues { (_, f) -> TitleFacts(f.genres, f.imdb?.toDouble(), f.year) },
            cards =
                meta.titles.mapValues { (id, f) ->
                    TitleCard(id, f.kind.db, f.title, f.subtitle, f.poster, f.year)
                },
            genreNames = meta.genres,
        )
    }
}
