package nl.lijstr.stats.calculation

import java.time.LocalDate

data class MemberScore(
    val userId: Long,
    val avg: Double?,
    val n: Int,
)

data class Overlap(
    val userIds: List<Long>,
    /** pct per pair in [userIds] order; null on the diagonal and under 20 co-rated. */
    val pct: List<List<Int?>>,
)

data class Watcher(
    val userId: Long,
    val episodes: Int,
)

data class UserScore(
    val userId: Long,
    val score: Double,
)

data class Divisive(
    val titleId: Long,
    val scores: List<UserScore>,
    val min: Double,
    val max: Double,
    val avg: Double,
)

data class Consensus(
    val titleId: Long,
    val avg: Double,
    val spread: Double,
    val n: Int,
)

data class GroupImdb(
    val titleId: Long,
    val avg: Double,
    val imdb: Double,
    val diff: Double,
)

data class GroupStats(
    val period: Period,
    val type: StatsType,
    val members: List<MemberScore>,
    val overlap: Overlap,
    val watchers: List<Watcher>,
    val divisive: List<Divisive>,
    val consensus: List<Consensus>,
    val vsImdb: List<GroupImdb>,
)

/** What a group's stats are made of: only shared members and titles on the group's list. */
data class GroupFacts(
    val memberIds: List<Long>,
    val scores: List<ScoreFact>,
    /** Every watch of the members (films and episodes). */
    val watches: List<WatchFact>,
    val listed: Set<Long>,
    val imdb: Map<Long, Double>,
    /** Taste match per pair (films, all-time). */
    val match: (Long, Long) -> Int?,
)

/** The Groep blocks of the stats page (calculations.md §10). */
object GroupStatsCalc {
    const val MIN_SCORES = 3
    const val CONSENSUS_FROM = 7.8
    const val TOP = 10
    const val TOP_IMDB = 20

    fun compute(
        facts: GroupFacts,
        period: Period,
        type: StatsType,
        today: LocalDate,
    ): GroupStats {
        val members = facts.memberIds.toSet()
        val scores =
            facts.scores.filter {
                it.userId in members && it.titleId in facts.listed && type.includes(it.show) &&
                    period.contains(it.date, today)
            }
        val perTitle = scores.groupBy { it.titleId }.filterValues { it.size >= MIN_SCORES }
        return GroupStats(
            period = period,
            type = type,
            members =
                facts.memberIds
                    .map { u ->
                        scores.filter { it.userId == u }.let {
                            MemberScore(
                                u,
                                it
                                    .map { s ->
                                        s.score
                                    }.mean1(),
                                it.size,
                            )
                        }
                    }.sortedWith(compareBy(nullsLast()) { it.avg }),
            overlap =
                Overlap(
                    facts.memberIds,
                    facts.memberIds.map { a ->
                        facts.memberIds.map { b ->
                            if (a ==
                                b
                            ) {
                                null
                            } else {
                                facts.match(a, b)
                            }
                        }
                    },
                ),
            watchers =
                facts.memberIds
                    .map { u ->
                        Watcher(
                            u,
                            facts.watches.count {
                                it.userId == u && it.episodeId != null &&
                                    period.contains(it.date, today)
                            },
                        )
                    }.sortedByDescending { it.episodes },
            divisive = divisive(perTitle),
            consensus = consensus(perTitle),
            vsImdb = vsImdb(perTitle, facts.imdb),
        )
    }

    fun divisive(perTitle: Map<Long, List<ScoreFact>>): List<Divisive> =
        perTitle
            .map { (t, ss) ->
                val xs = ss.map { it.score }
                Divisive(
                    t,
                    ss.map { UserScore(it.userId, it.score) }.sortedByDescending { it.score },
                    xs.min(),
                    xs.max(),
                    xs.mean1()!!,
                )
            }.sortedWith(compareByDescending<Divisive> { it.max - it.min }.thenBy { it.titleId })
            .take(TOP)

    fun consensus(perTitle: Map<Long, List<ScoreFact>>): List<Consensus> =
        perTitle
            .map { (t, ss) ->
                val xs = ss.map { it.score }
                Consensus(t, xs.mean1()!!, PersonalStatsCalc.round1(xs.max() - xs.min()), xs.size)
            }.filter { it.avg >= CONSENSUS_FROM }
            .sortedWith(compareBy<Consensus> { it.spread }.thenByDescending { it.avg })
            .take(TOP)

    /** Group mean − IMDb, ascending (we're lower first); both ends when there are more than 20. */
    fun vsImdb(
        perTitle: Map<Long, List<ScoreFact>>,
        imdb: Map<Long, Double>,
    ): List<GroupImdb> {
        val all =
            perTitle
                .mapNotNull { (t, ss) ->
                    imdb[t]?.let { i ->
                        val avg = ss.map { it.score }.mean1()!!
                        GroupImdb(t, avg, i, PersonalStatsCalc.round1(avg - i))
                    }
                }.sortedWith(compareBy<GroupImdb> { it.diff }.thenBy { it.titleId })
        return if (all.size <= TOP_IMDB) all else all.take(TOP_IMDB / 2) + all.takeLast(TOP_IMDB / 2)
    }
}
