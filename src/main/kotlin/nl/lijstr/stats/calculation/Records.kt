package nl.lijstr.stats.calculation

import java.time.LocalDate
import java.time.YearMonth

data class Streak(
    val days: Int,
    val from: LocalDate,
    val to: LocalDate,
)

data class Binge(
    val titleId: Long,
    val n: Int,
    val date: LocalDate,
)

data class Bucket(
    /** `2026-03`, or `2024` per year. */
    val key: String,
    val films: Int,
    val filmMinutes: Int,
    val episodes: Int,
    val episodeMinutes: Int,
)

/** Streaks, binges and the watch-time buckets; only dated watches take part. */
object Records {
    /** Most consecutive days with at least one watch; the latest wins a tie. */
    fun streak(dates: Collection<LocalDate>): Streak? {
        val days = dates.toSortedSet()
        if (days.isEmpty()) return null
        var best = Streak(1, days.first(), days.first())
        var start = days.first()
        var prev = days.first()
        days.drop(1).forEach { d ->
            if (d != prev.plusDays(1)) start = d
            prev = d
            val len = (d.toEpochDay() - start.toEpochDay() + 1).toInt()
            if (len >= best.days) best = Streak(len, start, d)
        }
        return best
    }

    /** Most episodes of one show on one day; the latest wins a tie. */
    fun binge(watches: Collection<WatchFact>): Binge? =
        watches
            .filter { it.episodeId != null && it.date != null }
            .groupingBy { it.titleId to it.date!! }
            .eachCount()
            .map { (k, n) -> Binge(k.first, n, k.second) }
            .maxWithOrNull(compareBy<Binge> { it.n }.thenBy { it.date })

    /** Months of the period (12 back, or this year so far), or years under all. */
    fun bucketKeys(
        period: Period,
        today: LocalDate,
        firstYear: Int?,
    ): List<String> {
        val now = YearMonth.from(today)
        return when (period) {
            Period.TWELVE_MONTHS -> (MONTHS - 1 downTo 0).map { now.minusMonths(it.toLong()).toString() }
            Period.YEAR -> (1..today.monthValue).map { YearMonth.of(today.year, it).toString() }
            Period.ALL -> ((firstYear ?: today.year).coerceAtMost(today.year)..today.year).map { it.toString() }
        }
    }

    fun buckets(
        period: Period,
        today: LocalDate,
        watches: Collection<WatchFact>,
    ): List<Bucket> {
        val dated = watches.filter { it.date != null && period.contains(it.date, today) }
        val key: (LocalDate) -> String =
            if (period ==
                Period.ALL
            ) {
                { d -> d.year.toString() }
            } else {
                { d -> YearMonth.from(d).toString() }
            }
        val byKey = dated.groupBy { key(it.date!!) }
        val firstYear = dated.minOfOrNull { it.date!!.year }
        return bucketKeys(period, today, firstYear).map { k ->
            val ws = byKey[k].orEmpty()
            val (eps, films) = ws.partition { it.show }
            Bucket(k, films.size, films.sumOf { it.minutes }, eps.size, eps.sumOf { it.minutes })
        }
    }

    /** Films per calendar month of [year], January first. */
    fun perMonth(
        year: Int,
        films: Collection<WatchFact>,
    ): List<Int> {
        val counts = films.filter { it.date?.year == year }.groupingBy { it.date!!.monthValue }.eachCount()
        return (1..MONTHS).map { counts[it] ?: 0 }
    }

    private const val MONTHS = 12
}
