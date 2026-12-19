package nl.lijstr.stats.calculation

/** The group's Year in Review cards (calculations.md §11): only listed titles and shared members. */
object GroupYearCalc {
    /** Scores in the year to compete for strictest / kindest (Leon, 14 Dec: 10, not 20 or 3). */
    const val MIN_JUDGE_SCORES = 10

    fun group(
        year: Int,
        facts: GroupFacts,
        reviews: Map<Long, Int>,
    ): YirGroup {
        val members = facts.memberIds.toSet()
        val watches =
            facts.watches.filter {
                it.userId in members && it.date?.year == year && it.titleId in facts.listed
            }
        val scores = facts.scores.filter { it.userId in members && it.date.year == year && it.titleId in facts.listed }
        val old = YearReviewCalc.oldLijstr(year, watches)
        val titles = if (old) scores.map { it.titleId }.toSet() else watches.map { it.titleId }.toSet()
        val totals =
            YirGroupTotals(
                minutes = if (old) null else watches.sumOf { it.minutes },
                titles = titles.size,
                watches = if (old) scores.size else watches.size,
                memberIds = facts.memberIds,
            ).takeIf { it.titles > 0 }
        val perTitle =
            scores
                .filter { old || it.titleId in titles }
                .groupBy { it.titleId }
                .filterValues { it.size >= YearReviewCalc.MIN_OTHERS }
        return YirGroup(
            totals = totals,
            favourite =
                perTitle
                    .map { (t, ss) -> YirGroupFavourite(t, ss.map { it.score }.mean1()!!, ss.size) }
                    .maxWithOrNull(compareBy<YirGroupFavourite> { it.avg }.thenBy { it.n }),
            divisive =
                GroupStatsCalc.divisive(perTitle).firstOrNull()?.let {
                    YirGroupDivisive(it.titleId, it.scores.last(), it.scores.first())
                },
            awards = awards(facts.memberIds, scores, watches, old, reviews),
        )
    }

    private fun awards(
        memberIds: List<Long>,
        scores: List<ScoreFact>,
        watches: List<WatchFact>,
        old: Boolean,
        reviews: Map<Long, Int>,
    ): YirAwards? {
        // Strictest and kindest only compare people with enough scores that year, and need two of them.
        val means =
            memberIds
                .mapNotNull { u ->
                    val mine = scores.filter { it.userId == u }
                    if (mine.size < MIN_JUDGE_SCORES) null else UserValue(u, mine.map { it.score }.mean1()!!)
                }.takeIf { it.size >= 2 }
                .orEmpty()
        val films = memberIds.map { u -> UserValue(u, filmsOf(u, scores, watches, old).toDouble()) }
        val episodes =
            memberIds.map { u ->
                UserValue(u, watches.count { it.userId == u && it.episodeId != null }.toDouble())
            }
        val topReviewer = reviews.filter { it.key in memberIds && it.value > 0 }.maxByOrNull { it.value }
        val awards =
            YirAwards(
                strictest = means.minByOrNull { it.value },
                kindest = means.maxByOrNull { it.value },
                mostFilms = films.filter { it.value > 0 }.maxByOrNull { it.value },
                binger = episodes.filter { it.value > 0 }.maxByOrNull { it.value },
                mostReviews = topReviewer?.let { UserValue(it.key, it.value.toDouble()) },
            )
        val given = listOfNotNull(awards.strictest, awards.kindest, awards.mostFilms, awards.binger, awards.mostReviews)
        return awards.takeIf { given.isNotEmpty() }
    }

    /** Old-Lijstr years count scored films, later years distinct films watched. */
    private fun filmsOf(
        userId: Long,
        scores: List<ScoreFact>,
        watches: List<WatchFact>,
        old: Boolean,
    ): Int =
        if (old) {
            scores.count { it.userId == userId && !it.show }
        } else {
            watches
                .filter { it.userId == userId && !it.show }
                .map { it.titleId }
                .toSet()
                .size
        }
}
