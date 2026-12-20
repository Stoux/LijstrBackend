package nl.lijstr.stats.calculation

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

data class Kpis(
    val minutes: Int,
    /** Films seen in the period; under all also the undated ones. */
    val films: Int,
    /** Of those, how many you gave a score (any time). */
    val filmsScored: Int,
    /** Film watches in the period after an earlier watch of the same film. */
    val rewatches: Int,
    /** Shows with an episode watch in the period. */
    val shows: Int,
    val showsFinished: Int,
    val episodes: Int,
    val avg: Double?,
    val scored: Int,
)

data class Scoring(
    val avg: Double?,
    val n: Int,
    /** Scores per whole number: index 0 = 0-0.9 ... 9 = 9-10. */
    val dist: List<Int>,
)

data class GenreStat(
    val id: Int,
    val name: String,
    val n: Int,
    val avg: Double?,
)

data class Counted(
    val titleId: Long,
    val n: Int,
)

data class ScoredTitle(
    val titleId: Long,
    val score: Double,
)

data class PersonalRecords(
    val streak: Streak?,
    val binge: Binge?,
    val rewatched: Counted?,
    val strictest: ScoredTitle?,
    val finished: Int,
    val stopped: Int,
)

data class WhereShare(
    val kind: String,
    val connectionId: Long?,
    val n: Int,
    val pct: Int,
)

data class ImdbDiff(
    val titleId: Long,
    val me: Double,
    val imdb: Double,
    val diff: Double,
)

data class Compare(
    val userId: Long,
    val pct: Int?,
    val n: Int,
)

data class PersonalStats(
    val period: Period,
    val type: StatsType,
    val from: LocalDate?,
    val to: LocalDate,
    val kpis: Kpis,
    val buckets: List<Bucket>,
    val scoring: Scoring,
    val genres: List<GenreStat>,
    val records: PersonalRecords,
    val where: List<WhereShare>,
    val vsImdb: List<ImdbDiff>,
    val compare: List<Compare>,
)

/** One person's facts, all-time; [compute] cuts them to a period and type. */
data class PersonFacts(
    val watches: List<WatchFact>,
    val scores: List<ScoreFact>,
    val shows: List<ShowOutcome>,
    val titles: Map<Long, TitleFacts>,
    val genreNames: Map<Int, String>,
    /** Taste match with each co-member (films, all-time). */
    val matches: Map<Long, Pair<Int?, Int>> = emptyMap(),
)

/** The personal stats page (calculations.md §10). */
object PersonalStatsCalc {
    const val TOP_DIFFS = 20
    private const val BINS = 10
    private const val PERCENT = 100.0

    fun compute(
        facts: PersonFacts,
        period: Period,
        type: StatsType,
        today: LocalDate,
    ): PersonalStats {
        val watches = facts.watches.filter { type.includes(it.show) && period.contains(it.date, today) }
        val scores = facts.scores.filter { type.includes(it.show) && period.contains(it.date, today) }
        return PersonalStats(
            period = period,
            type = type,
            from = period.from(today),
            to = today,
            kpis = kpis(facts, watches, scores, period, today),
            buckets = Records.buckets(period, today, watches),
            scoring = scoring(scores),
            genres = genres(scores, facts),
            records = records(facts, watches, scores, period, today, type),
            where = where(watches),
            vsImdb = vsImdb(scores, facts.titles),
            compare =
                facts.matches.map { (u, m) -> Compare(u, m.first, m.second) }.sortedWith(
                    compareByDescending<Compare> {
                        it.pct
                            ?: -1
                    }.thenByDescending { it.n },
                ),
        )
    }

    private fun kpis(
        facts: PersonFacts,
        watches: List<WatchFact>,
        scores: List<ScoreFact>,
        period: Period,
        today: LocalDate,
    ): Kpis {
        val films = watches.filter { !it.show }
        val filmIds = films.map { it.titleId }.toSet()
        val scoredFilms =
            facts.scores
                .filter { !it.show }
                .map { it.titleId }
                .toSet()
        val episodes = watches.filter { it.show && it.episodeId != null }
        return Kpis(
            // Undated watches (old Lijstr) only reach here under all: a film yes counts once.
            // A whole-show watch without episodes has no real runtime, so it stays out.
            minutes = watches.filter { it.date != null || !it.show || it.episodeId != null }.sumOf { it.minutes },
            films = filmIds.size,
            filmsScored = filmIds.count { it in scoredFilms },
            rewatches = rewatches(facts.watches, films),
            shows = episodes.map { it.titleId }.toSet().size,
            showsFinished = facts.shows.count { it.finished && period.contains(it.lastAt, today) },
            episodes = episodes.size,
            avg = scores.map { it.score }.mean1(),
            scored = scores.size,
        )
    }

    /** A film watch with another watch of that film before it (undated ones count as earlier). */
    private fun rewatches(
        all: List<WatchFact>,
        inPeriod: List<WatchFact>,
    ): Int {
        val byTitle = all.filter { !it.show }.groupBy { it.titleId }
        return inPeriod.count { w ->
            byTitle[w.titleId].orEmpty().any { o ->
                o !== w &&
                    (o.date == null || (w.date != null && o.date.isBefore(w.date)))
            }
        }
    }

    fun scoring(scores: List<ScoreFact>): Scoring {
        val dist = IntArray(BINS)
        scores.forEach { dist[floor(it.score).toInt().coerceIn(0, BINS - 1)]++ }
        return Scoring(scores.map { it.score }.mean1(), scores.size, dist.toList())
    }

    /** Every genre of a scored title counts; most scored first. */
    fun genres(
        scores: List<ScoreFact>,
        facts: PersonFacts,
    ): List<GenreStat> =
        scores
            .flatMap { s ->
                facts.titles[s.titleId]
                    ?.genres
                    .orEmpty()
                    .map { it to s.score }
            }.groupBy({ it.first }, { it.second })
            .map { (g, xs) -> GenreStat(g, facts.genreNames[g] ?: g.toString(), xs.size, xs.mean1()) }
            .sortedWith(compareByDescending<GenreStat> { it.n }.thenBy { it.name })

    private fun records(
        facts: PersonFacts,
        watches: List<WatchFact>,
        scores: List<ScoreFact>,
        period: Period,
        today: LocalDate,
        type: StatsType,
    ): PersonalRecords {
        // Streaks count any watch, whatever the toggle.
        val allDated = facts.watches.filter { it.date != null && period.contains(it.date, today) }
        val filmsInPeriod = watches.filter { !it.show }.map { it.titleId }.toSet()
        val rewatched =
            facts.watches
                .filter { !it.show && it.titleId in filmsInPeriod }
                .groupingBy { it.titleId }
                .eachCount()
                .filterValues { it >= 2 }
                .maxByOrNull { it.value }
                ?.let { Counted(it.key, it.value) }
        val shows = facts.shows.filter { type != StatsType.MOVIE && period.contains(it.lastAt, today) }
        return PersonalRecords(
            streak = Records.streak(allDated.mapNotNull { it.date }),
            binge = if (type == StatsType.MOVIE) null else Records.binge(watches),
            rewatched = if (type == StatsType.SHOW) null else rewatched,
            strictest =
                scores
                    .minWithOrNull(
                        compareBy<ScoreFact> {
                            it.score
                        }.thenByDescending { it.date },
                    )?.let { ScoredTitle(it.titleId, it.score) },
            finished = shows.count { it.finished },
            stopped = shows.count { it.stopped },
        )
    }

    /** Share of dated watches per place; a server counts per connection. */
    fun where(watches: List<WatchFact>): List<WhereShare> {
        val dated = watches.filter { it.date != null && it.whereKind != null }
        if (dated.isEmpty()) return emptyList()
        return dated
            .groupingBy { it.whereKind!! to it.connectionId }
            .eachCount()
            .map { (k, n) -> WhereShare(k.first, k.second, n, (PERCENT * n / dated.size).roundToInt()) }
            .sortedByDescending { it.n }
    }

    fun vsImdb(
        scores: List<ScoreFact>,
        titles: Map<Long, TitleFacts>,
    ): List<ImdbDiff> =
        scores
            .mapNotNull { s -> titles[s.titleId]?.imdb?.let { ImdbDiff(s.titleId, s.score, it, round1(s.score - it)) } }
            .sortedByDescending { abs(it.diff) }
            .take(TOP_DIFFS)

    fun round1(x: Double): Double = (x * BINS).roundToInt() / BINS.toDouble()
}
