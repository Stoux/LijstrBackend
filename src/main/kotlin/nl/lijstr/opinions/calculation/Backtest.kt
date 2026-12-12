package nl.lijstr.opinions.calculation

import kotlin.math.abs

enum class Method {
    OWN_AVERAGE,
    IMDB,
    GROUP_AVERAGE,
    WEIGHTED_GROUP,
    BLEND,
    IMDB_OFFSET,
}

data class MethodResult(
    val meanError: Double,
    val withinOne: Double,
    val predictions: Int,
)

/**
 * Leave-one-out backtest of calculations.md §4: hide each score, predict it from the rest with
 * every method, compare. Taste matches come from the full data (as in the original run); means
 * and offsets leave the hidden score out.
 */
object Backtest {
    fun run(
        scores: Map<Long, Map<Long, Double>>,
        imdb: Map<Long, Double>,
    ): Map<Method, MethodResult> {
        val users = scores.keys.toList()
        val matches =
            users
                .flatMap { a ->
                    users.filter { it > a }.map { b ->
                        (a to b) to
                            TasteMatch.of(scores.getValue(a), scores.getValue(b)).pct
                    }
                }.toMap()
        val errors = Method.entries.associateWith { mutableListOf<Double>() }
        scores.forEach { (user, own) ->
            own.forEach { (title, actual) ->
                predict(user, title, scores, imdb, matches).forEach { (method, predicted) ->
                    predicted?.let { errors.getValue(method) += abs(it - actual) }
                }
            }
        }
        return errors.mapValues { (_, e) ->
            MethodResult(
                if (e.isEmpty()) Double.NaN else e.average(),
                e.count { it <= 1.0 }.toDouble() / e.size.coerceAtLeast(1),
                e.size,
            )
        }
    }

    private fun predict(
        user: Long,
        title: Long,
        scores: Map<Long, Map<Long, Double>>,
        imdb: Map<Long, Double>,
        matches: Map<Pair<Long, Long>, Int?>,
    ): Map<Method, Double?> {
        val rest = scores.getValue(user) - title
        val offsets = rest.entries.mapNotNull { (t, s) -> imdb[t]?.let { s - it } }
        val habits = Habits(rest.values.average(), offsets.averageOrNull())
        val others =
            scores
                .filterKeys { it != user }
                .mapNotNull { (other, theirs) ->
                    val pair = minOf(user, other) to maxOf(user, other)
                    theirs[title]?.let { OtherScore(it, theirs.values.average(), matches[pair]) }
                }
        val titleImdb = imdb[title]
        return mapOf(
            Method.OWN_AVERAGE to habits.mean,
            Method.IMDB to titleImdb,
            Method.GROUP_AVERAGE to others.map { it.score }.averageOrNull(),
            Method.WEIGHTED_GROUP to Expected.groupPart(habits, others),
            Method.BLEND to Expected.of(habits, others, titleImdb),
            Method.IMDB_OFFSET to titleImdb?.let { Expected.of(habits, emptyList(), it) },
        )
    }

    private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()
}
