package nl.lijstr.stats.calculation

import kotlin.math.abs
import kotlin.math.roundToInt

data class YirTotals(
    /** Null for old-Lijstr years: no watch dates, so no hours. */
    val minutes: Int?,
    val films: Int,
    val episodes: Int,
    val scores: Int,
    val reviews: Int,
)

data class YirNumber1(
    val titleId: Long,
    val score: Double,
    /** Who else in your groups scored it highest. */
    val alsoTop: UserScore?,
)

data class YirLetdown(
    val titleId: Long,
    val score: Double,
    val imdb: Double?,
)

data class YirShowOfYear(
    val titleId: Long,
    val episodes: Int,
    val progress: String?,
    val score: Double?,
    val seasons: Int,
    val total: Int,
)

data class YirSeries(
    val finished: Int,
    val started: Int,
    val stopped: Int,
    val episodes: Int,
    val finishedShows: List<Long>,
    val stoppedShows: List<Long>,
)

data class YirTwin(
    val best: Compare,
    val worst: Compare?,
)

data class YirClash(
    val titleId: Long,
    val me: Double,
    val others: Double,
    val n: Int,
)

data class YirRecords(
    val streak: Streak?,
    /** 1-12. */
    val busiestMonth: Int?,
    val busiestFilms: Int,
    val perMonth: List<Int>,
)

data class GenrePct(
    val id: Int,
    val name: String,
    val pct: Int,
)

data class TitleYear(
    val titleId: Long,
    val year: Int,
)

data class YirTaste(
    val genres: List<GenrePct>,
    val oldest: TitleYear?,
)

/** The Ik cards in story order; a null card is skipped. */
data class YirMe(
    val totals: YirTotals?,
    val number1: YirNumber1?,
    val letdown: YirLetdown?,
    val showOfYear: YirShowOfYear?,
    val seriesNumbers: YirSeries?,
    val twin: YirTwin?,
    val clash: YirClash?,
    val records: YirRecords?,
    val taste: YirTaste?,
)

data class YirGroupTotals(
    val minutes: Int?,
    val titles: Int,
    val watches: Int,
    val memberIds: List<Long>,
)

data class YirGroupFavourite(
    val titleId: Long,
    val avg: Double,
    val n: Int,
)

data class YirGroupDivisive(
    val titleId: Long,
    val low: UserScore,
    val high: UserScore,
)

data class UserValue(
    val userId: Long,
    val value: Double,
)

data class YirAwards(
    val strictest: UserValue?,
    val kindest: UserValue?,
    val mostFilms: UserValue?,
    val binger: UserValue?,
    val mostReviews: UserValue?,
)

/** The group cards in story order; a null card is skipped. */
data class YirGroup(
    val totals: YirGroupTotals?,
    val favourite: YirGroupFavourite?,
    val divisive: YirGroupDivisive?,
    val awards: YirAwards?,
)

/** Others' latest film scores the viewer may compare with (shared members, titles on a shared list). */
data class Others(
    val scores: Map<Long, List<UserScore>>,
)

/** Year in Review cards (calculations.md §11). */
object YearReviewCalc {
    const val MIN_TWIN = 50
    const val MIN_OTHERS = 3
    private const val TOP_GENRES = 4
    private const val FINISHED_SHOWN = 3
    private const val STOPPED_SHOWN = 2
    private const val PERCENT = 100.0

    /** A year without any dated watch is an old-Lijstr year: everything comes from scores. */
    fun oldLijstr(
        year: Int,
        watches: Collection<WatchFact>,
    ): Boolean = watches.none { it.date?.year == year }

    fun me(
        year: Int,
        facts: PersonFacts,
        others: Others,
    ): YirMe {
        val old = oldLijstr(year, facts.watches)
        val watches = facts.watches.filter { it.date?.year == year }
        val scores = facts.scores.filter { it.date.year == year }
        val films =
            if (old) {
                scores
                    .filter {
                        !it.show
                    }.map { it.titleId }
                    .toSet()
            } else {
                watches.filter { !it.show }.map { it.titleId }.toSet()
            }
        val episodes = watches.filter { it.episodeId != null }
        val totals =
            YirTotals(
                minutes = if (old) null else watches.sumOf { it.minutes },
                films = films.size,
                episodes = episodes.size,
                scores = scores.size,
                reviews = scores.count { it.review },
            ).takeIf { it.films + it.episodes + it.scores > 0 }
        return YirMe(
            totals = totals,
            number1 = number1(scores, others),
            letdown = letdown(scores, facts.titles),
            showOfYear = if (old) null else showOfYear(year, episodes, facts),
            seriesNumbers = if (old) null else series(year, episodes, facts.shows),
            twin = twin(facts.matches),
            clash = clash(scores, others),
            records = if (old) null else records(year, watches),
            taste = taste(films, facts),
        )
    }

    /** Highest score given that year; a tie goes to the most recent. */
    fun number1(
        scores: List<ScoreFact>,
        others: Others,
    ): YirNumber1? =
        scores.filter { !it.show }.maxWithOrNull(compareBy<ScoreFact> { it.score }.thenBy { it.date })?.let { s ->
            YirNumber1(s.titleId, s.score, others.scores[s.titleId].orEmpty().maxByOrNull { it.score })
        }

    fun letdown(
        scores: List<ScoreFact>,
        titles: Map<Long, TitleFacts>,
    ): YirLetdown? =
        scores.filter { !it.show }.minWithOrNull(compareBy<ScoreFact> { it.score }.thenByDescending { it.date })?.let {
            YirLetdown(it.titleId, it.score, titles[it.titleId]?.imdb)
        }

    private fun showOfYear(
        year: Int,
        episodes: List<WatchFact>,
        facts: PersonFacts,
    ): YirShowOfYear? {
        val top =
            episodes.groupingBy { it.titleId }.eachCount().maxWithOrNull(compareBy({ it.value }, { -it.key }))
                ?: return null
        val outcome = facts.shows.firstOrNull { it.titleId == top.key }
        val score =
            facts.scores
                .filter {
                    it.show && it.titleId == top.key && it.date.year <= year
                }.maxByOrNull { it.date }
                ?.score
        return YirShowOfYear(
            top.key,
            top.value,
            outcome?.progress,
            score,
            outcome?.seasons ?: 0,
            outcome?.episodes ?: 0,
        )
    }

    private fun series(
        year: Int,
        episodes: List<WatchFact>,
        shows: List<ShowOutcome>,
    ): YirSeries? {
        val finished = shows.filter { it.finished && it.lastAt?.year == year }.sortedByDescending { it.lastAt }
        val stopped = shows.filter { it.stopped && it.lastAt?.year == year }.sortedByDescending { it.lastAt }
        val started = shows.count { it.firstAt?.year == year }
        if (episodes.isEmpty() && finished.isEmpty() && stopped.isEmpty()) return null
        return YirSeries(
            finished.size,
            started,
            stopped.size,
            episodes.size,
            finished.take(FINISHED_SHOWN).map { it.titleId },
            stopped.take(STOPPED_SHOWN).map { it.titleId },
        )
    }

    /** Highest all-time match among people with ≥ 50 co-rated films, plus the lowest. */
    fun twin(matches: Map<Long, Pair<Int?, Int>>): YirTwin? {
        val ok =
            matches
                .filter { (_, m) -> m.first != null && m.second >= MIN_TWIN }
                .map { (u, m) -> Compare(u, m.first, m.second) }
                .sortedWith(compareByDescending<Compare> { it.pct }.thenByDescending { it.n })
        if (ok.isEmpty()) return null
        return YirTwin(ok.first(), ok.last().takeIf { ok.size > 1 })
    }

    /** Largest |you − mean of others| with at least 3 others. */
    fun clash(
        scores: List<ScoreFact>,
        others: Others,
    ): YirClash? =
        scores
            .filter { !it.show }
            .mapNotNull { s ->
                val theirs = others.scores[s.titleId].orEmpty()
                if (theirs.size <
                    MIN_OTHERS
                ) {
                    null
                } else {
                    YirClash(s.titleId, s.score, theirs.map { it.score }.mean1()!!, theirs.size)
                }
            }.maxWithOrNull(compareBy<YirClash> { abs(it.me - it.others) }.thenBy { -it.titleId })

    private fun records(
        year: Int,
        watches: List<WatchFact>,
    ): YirRecords {
        val perMonth = Records.perMonth(year, watches.filter { !it.show })
        val busiest = perMonth.max()
        return YirRecords(
            streak = Records.streak(watches.mapNotNull { it.date }),
            busiestMonth = if (busiest == 0) null else perMonth.lastIndexOf(busiest) + 1,
            busiestFilms = busiest,
            perMonth = perMonth,
        )
    }

    /** Main (first) genre share of the year's films, and the oldest one. */
    fun taste(
        films: Set<Long>,
        facts: PersonFacts,
    ): YirTaste? {
        if (films.isEmpty()) return null
        val main = films.mapNotNull { facts.titles[it]?.genres?.firstOrNull() }
        val genres =
            main
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
                .take(TOP_GENRES)
                .map { (g, n) ->
                    GenrePct(g, facts.genreNames[g] ?: g.toString(), (PERCENT * n / films.size).roundToInt())
                }
        val oldest =
            films
                .mapNotNull { t -> facts.titles[t]?.year?.let { TitleYear(t, it) } }
                .minWithOrNull(compareBy<TitleYear> { it.year }.thenBy { it.titleId })
        return YirTaste(genres, oldest)
    }
}
