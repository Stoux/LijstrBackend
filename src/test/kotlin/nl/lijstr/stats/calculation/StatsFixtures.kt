package nl.lijstr.stats.calculation

import java.time.LocalDate

/** Small builders for the stats maths tests; ids and dates are fictional. */
object StatsFixtures {
    val TODAY: LocalDate = LocalDate.parse("2026-12-12")

    fun d(s: String): LocalDate = LocalDate.parse(s)

    fun film(
        title: Long,
        date: String?,
        user: Long = 1,
        minutes: Int = 100,
        where: String? = null,
        connection: Long? = null,
    ) = WatchFact(user, title, false, null, date?.let(::d), minutes, where, connection)

    fun episode(
        show: Long,
        episode: Long,
        date: String?,
        user: Long = 1,
        minutes: Int = 45,
    ) = WatchFact(user, show, true, episode, date?.let(::d), minutes, null, null)

    fun score(
        title: Long,
        score: Double,
        date: String,
        user: Long = 1,
        show: Boolean = false,
        review: Boolean = false,
    ) = ScoreFact(user, title, show, score, d(date), review)
}
