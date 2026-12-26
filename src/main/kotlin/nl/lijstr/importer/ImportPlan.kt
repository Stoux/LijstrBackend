package nl.lijstr.importer

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.OffsetDateTime

/**
 * The old data mapped to new rows (import-mapping.md), still keyed by old movie ids: the writer maps
 * them to title ids and parks the rows of unmatched movies. Pure, so every rule is unit tested.
 */
data class ImportPlan(
    val users: List<UserRow>,
    val permissions: List<PermissionRow>,
    val settings: List<SettingRow>,
    val groupTitles: List<GroupTitleRow>,
    val states: List<StateRow>,
    val ratings: List<RatingRow>,
    val answers: List<AnswerRow>,
    val watches: List<WatchRow>,
    val comments: List<CommentRow>,
    val lists: List<ListRow>,
    val fieldHistory: List<FieldHistoryRow>,
    val memeQuotes: List<LegacyMemeQuote>,
    val memeImages: List<LegacyMemeImage>,
    val skipped: Map<String, Int>,
) {
    companion object {
        fun of(data: LegacyData): ImportPlan = Planner(data).plan()
    }
}

data class UserRow(
    val id: Long,
    val username: String,
    val displayName: String,
    val email: String,
    val passwordHash: String,
    val createdAt: OffsetDateTime?,
)

data class PermissionRow(
    val userId: Long,
    val permission: String,
    val grantedAt: OffsetDateTime?,
)

data class SettingRow(
    val userId: Long,
    val digestInterval: String,
    val digestDay: Int?,
)

data class GroupTitleRow(
    val movieId: Long,
    val addedBy: Long?,
    val addedAt: OffsetDateTime?,
)

data class StateRow(
    val userId: Long,
    val movieId: Long,
    val answer: String,
    val wantToSee: Boolean,
    val answeredAt: OffsetDateTime?,
    val updatedAt: OffsetDateTime?,
)

data class RatingRow(
    val userId: Long,
    val movieId: Long,
    val score: BigDecimal?,
    val review: String?,
    val latest: Boolean,
    val createdAt: OffsetDateTime?,
    val supersededAt: OffsetDateTime?,
)

/** An older answer without a score or review ("Eerder: nee"). */
data class AnswerRow(
    val userId: Long,
    val movieId: Long,
    val answer: String,
    val createdAt: OffsetDateTime?,
    val supersededAt: OffsetDateTime?,
)

data class WatchRow(
    val userId: Long,
    val movieId: Long,
    val createdAt: OffsetDateTime?,
)

data class CommentRow(
    val authorId: Long,
    val movieId: Long,
    val body: String,
    val createdAt: OffsetDateTime?,
)

data class ListRow(
    val id: Long,
    val name: String,
    val slug: String,
    val description: String?,
    val createdAt: OffsetDateTime?,
    val movieIds: List<Long>,
)

data class FieldHistoryRow(
    val movieId: Long,
    val field: String,
    val oldValue: String?,
    val newValue: String?,
    val at: OffsetDateTime?,
)

/** Old seen ordinal to the new answer. */
enum class Seen(
    val answer: String,
) {
    YES("yes"),
    NO("no"),
    UNKNOWN("unsure"),
    ;

    companion object {
        fun of(ordinal: Int): Seen = entries.getOrElse(ordinal) { UNKNOWN }
    }
}

private class Planner(
    private val data: LegacyData,
) {
    private val userIds = data.users.map { it.id }.toSet()
    private val movieIds = data.movies.map { it.id }.toSet()
    private val skipped = mutableMapOf<String, Int>()

    fun plan(): ImportPlan {
        val chains = ratingChains()
        val quotes = data.memeQuotes.filter { !it.quote.isNullOrBlank() }
        skip("meme quote without text", data.memeQuotes.size - quotes.size)
        return ImportPlan(
            users = data.users.map { it.toRow() },
            permissions = permissions(),
            settings = data.users.map { u -> Digest.of(u.id, data.emailSettings.lastOrNull { it.userId == u.id }) },
            groupTitles = data.movies.map { GroupTitleRow(it.id, it.addedById?.takeIf(userIds::contains), it.created) },
            states = states(chains),
            ratings = chains.flatMap(::ratingRows),
            answers = chains.flatMap(::answerRows),
            watches = chains.mapNotNull(::watch),
            comments = comments(),
            lists = lists(),
            fieldHistory = fieldHistory(),
            memeQuotes = quotes,
            memeImages = data.memeImages,
            skipped = skipped.toMap(),
        )
    }

    private fun LegacyUser.toRow() =
        UserRow(id, username, displayName?.takeIf(String::isNotBlank) ?: username, email, passwordHash, created)

    /** Every version per (user, movie), oldest first; the newest row flagged latest is the current one. */
    private fun ratingChains(): List<RatingChain> {
        val valid = data.ratings.filter { it.userId in userIds && it.movieId in movieIds }
        skip("rating row without a known user or movie", data.ratings.size - valid.size)
        return valid
            .groupBy { it.userId!! to it.movieId!! }
            .map { (key, rows) ->
                val versions = rows.sortedWith(compareBy<LegacyRating>({ it.lastModified ?: it.created }, { it.id }))
                val current = versions.lastOrNull { it.latest } ?: versions.last()
                skip("duplicate latest rating row (kept the newest)", rows.count { it.latest } - 1)
                RatingChain(key.first, key.second, versions.filter { it !== current } + current)
            }
    }

    private fun ratingRows(chain: RatingChain): List<RatingRow> =
        chain.versions.mapIndexedNotNull { i, v ->
            val review = v.comment?.takeIf(String::isNotBlank)
            val isLatest = i == chain.versions.lastIndex
            if (v.score == null && review == null) return@mapIndexedNotNull null
            val next = chain.versions.getOrNull(i + 1)
            RatingRow(chain.userId, chain.movieId, v.score, review, isLatest, v.time(), next?.time())
        }

    /** Older versions without a score or review: only their answer is left to keep. */
    private fun answerRows(chain: RatingChain): List<AnswerRow> =
        chain.versions.dropLast(1).mapIndexedNotNull { i, v ->
            if (v.score != null || !v.comment.isNullOrBlank()) return@mapIndexedNotNull null
            AnswerRow(chain.userId, chain.movieId, Seen.of(v.seen).answer, v.time(), chain.versions[i + 1].time())
        }

    private fun watch(chain: RatingChain): WatchRow? {
        if (Seen.of(chain.current.seen) != Seen.YES) return null
        // Logged when the oldest version of the current run of YES answers was made.
        val firstYes = chain.versions.takeLastWhile { Seen.of(it.seen) == Seen.YES }.first()
        return WatchRow(chain.userId, chain.movieId, firstYes.created ?: firstYes.time())
    }

    private fun states(chains: List<RatingChain>): List<StateRow> {
        val wants =
            data.metas
                .filter { it.wantToWatch && it.userId in userIds && it.movieId in movieIds }
                .associateBy { it.userId!! to it.movieId!! }
        skip("want-to-watch row without a known user or movie", data.metas.count { it.wantToWatch } - wants.size)
        val fromRatings =
            chains.map { c ->
                val want = wants[c.userId to c.movieId]
                val at = c.current.time()
                StateRow(
                    c.userId,
                    c.movieId,
                    Seen.of(c.current.seen).answer,
                    want != null,
                    at,
                    maxOfNullable(at, want?.lastModified),
                )
            }
        val rated = chains.map { it.userId to it.movieId }.toSet()
        val onlyWants =
            wants.filterKeys { it !in rated }.map { (key, meta) ->
                StateRow(key.first, key.second, "none", true, null, meta.lastModified)
            }
        return fromRatings + onlyWants
    }

    private fun permissions(): List<PermissionRow> =
        data.permissions
            .filter { it.userId in userIds }
            .mapNotNull { p -> PERMISSION_MAP[p.name]?.let { PermissionRow(p.userId, it, p.created) } }
            .distinctBy { it.userId to it.permission }

    private fun comments(): List<CommentRow> {
        val valid = data.comments.filter { it.userId in userIds && it.movieId in movieIds && it.text.isNotBlank() }
        skip("comment without a known user, movie or text", data.comments.size - valid.size)
        return valid.map { CommentRow(it.userId!!, it.movieId!!, it.text, it.created) }
    }

    private fun lists(): List<ListRow> {
        val slugs = mutableSetOf<String>()
        return data.collections.map { c ->
            val name = c.title?.takeIf(String::isNotBlank) ?: "Lijst ${c.id}"
            val base = Slug.of(name).ifEmpty { "lijst-${c.id}" }
            val slug = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { slugs.add(it) }
            val items = c.movieIds.filter { it in movieIds }
            skip("collection item for an unknown movie", c.movieIds.size - items.size)
            ListRow(c.id, name, slug, c.description?.takeIf(String::isNotBlank), c.created, items)
        }
    }

    private fun fieldHistory(): List<FieldHistoryRow> {
        val valid =
            data.fieldHistory.filter {
                it.className == MOVIE_CLASS && it.objectId in movieIds &&
                    it.field != null
            }
        skip("field history not on a known movie", data.fieldHistory.size - valid.size)
        return valid.map { FieldHistoryRow(it.objectId!!, it.field!!, it.oldValue, it.newValue, it.created) }
    }

    private fun skip(
        reason: String,
        count: Int,
    ) {
        if (count > 0) skipped.merge(reason, count, Int::plus)
    }

    private class RatingChain(
        val userId: Long,
        val movieId: Long,
        val versions: List<LegacyRating>,
    ) {
        val current: LegacyRating get() = versions.last()
    }

    private companion object {
        const val MOVIE_CLASS = "Movie"

        /** ROLE_USER and ROLE_MOVIE_MOD map to nothing: membership is enough, the approve flow is gone. */
        val PERMISSION_MAP = mapOf("ROLE_MOVIE" to "movies", "ROLE_ADMIN" to "admin")
    }
}

/** Old e-mail settings to the digest fields; no old row means the person got no digest. */
object Digest {
    private const val MAX_MONTH_DAY = 28

    fun of(
        userId: Long,
        old: LegacyEmailSetting?,
    ): SettingRow =
        when (old?.interval?.uppercase()) {
            "WEEKLY" -> SettingRow(userId, "weekly", weekday(old.dayOfWeek))
            "BIWEEKLY", "FORTNIGHTLY" -> SettingRow(userId, "fortnightly", weekday(old.dayOfWeek))
            "MONTHLY" -> SettingRow(userId, "monthly", old.dayOfMonth?.coerceIn(1, MAX_MONTH_DAY))
            else -> SettingRow(userId, "off", null)
        }

    private fun weekday(day: String?) = day?.let { runCatching { DayOfWeek.valueOf(it.uppercase()).value }.getOrNull() }
}

private fun LegacyRating.time() = lastModified ?: created

private fun maxOfNullable(
    a: OffsetDateTime?,
    b: OffsetDateTime?,
) = listOfNotNull(a, b).maxOrNull()

object Slug {
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun of(text: String): String =
        java.text.Normalizer
            .normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(NON_ALNUM, "-")
            .trim('-')
}
