package nl.lijstr.importer

import nl.lijstr.platform.jooq.Tables.ANSWER_VERSION
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.GROUP_MEMBER
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.LIST
import nl.lijstr.platform.jooq.Tables.LIST_ITEM
import nl.lijstr.platform.jooq.Tables.MEME_IMAGE
import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.Tables.UNMATCHED_TITLE
import nl.lijstr.platform.jooq.Tables.USER_PERMISSION
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import nl.lijstr.platform.jooq.Tables.WATCH
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Table
import org.jooq.impl.DSL

/** Counts straight from the dump rows, independent of [ImportPlan], minus the unmatched movies. */
internal class DumpCounts(
    private val data: LegacyData,
    private val unmatched: Set<Long>,
    private val titles: Map<Long, Long>,
) {
    private val userIds = data.users.map { it.id }.toSet()
    private val movieIds = data.movies.map { it.id }.toSet()

    /** The current version per (user, movie): the newest row flagged latest. */
    private val current =
        data.ratings
            .filter { it.latest && known(it.userId, it.movieId) }
            .groupBy { it.userId to it.movieId }
            .mapValues { (_, rows) -> rows.maxWith(compareBy({ it.lastModified ?: it.created }, { it.id })) }
            .values
    private val currentIds = current.map { it.id }.toSet()
    private val history =
        data.ratings.filter {
            known(it.userId, it.movieId) && it.id !in currentIds && (it.score != null || !it.comment.isNullOrBlank())
        }
    private val answerHistory =
        data.ratings.filter {
            known(it.userId, it.movieId) && it.id !in currentIds && it.score == null && it.comment.isNullOrBlank()
        }
    private val wants =
        data.metas.filter { it.wantToWatch && known(it.userId, it.movieId) }.distinctBy {
            it.userId to
                it.movieId
        }

    fun checks(actual: Map<String, Long>): List<CountCheck> =
        (people() + opinions() + rest()).map { (name, counts) ->
            CountCheck(name, counts.first, actual[name] ?: 0, counts.second)
        }

    fun perUser(userId: Long): Map<String, Long> {
        val mine = current.filter { it.userId == userId && it.movieId !in unmatched }
        val yes = mine.count { Seen.of(it.seen) == Seen.YES }.toLong()
        return mapOf(
            "yes" to yes,
            "no" to mine.count { Seen.of(it.seen) == Seen.NO }.toLong(),
            "unsure" to mine.count { Seen.of(it.seen) == Seen.UNKNOWN }.toLong(),
            "scores" to mine.count { it.score != null }.toLong(),
            "reviews" to mine.count { !it.comment.isNullOrBlank() }.toLong(),
            "watches" to yes,
            "want" to wants.count { it.userId == userId && it.movieId !in unmatched }.toLong(),
        )
    }

    private fun people(): List<Pair<String, Pair<Long, Long>>> {
        val permissions = data.permissions.filter { it.userId in userIds && it.name in PERMISSIONS }
        val digests = data.emailSettings.filter { it.userId in userIds && it.interval.uppercase() in DIGESTS }
        return listOf(
            "users" to only(data.users.size),
            "permissions" to only(permissions.distinctBy { it.userId to it.name }.size),
            "e-mail digests" to only(digests.distinctBy { it.userId }.size),
            "group members" to only(data.users.size),
            "group titles" to (
                titles.values
                    .toSet()
                    .size
                    .toLong() to unmatched.size.toLong()
            ),
        )
    }

    private fun opinions(): List<Pair<String, Pair<Long, Long>>> {
        val rated = data.ratings.filter { known(it.userId, it.movieId) }.map { it.userId to it.movieId }
        val pairs = (rated + wants.map { it.userId to it.movieId }).toSet()
        return listOf("title states" to split(pairs) { it.second }) +
            Seen.entries.map { s ->
                "answer ${s.answer}" to
                    split(current.filter { Seen.of(it.seen) == s }) { it.movieId }
            } +
            listOf(
                "want to see" to split(wants) { it.movieId },
                "latest scores" to split(current.filter { it.score != null }) { it.movieId },
                "latest reviews" to split(current.filter { !it.comment.isNullOrBlank() }) { it.movieId },
                "rating history" to split(history) { it.movieId },
                "answer history" to split(answerHistory) { it.movieId },
                "watches (undated)" to split(current.filter { Seen.of(it.seen) == Seen.YES }) { it.movieId },
                "comments" to
                    split(data.comments.filter { known(it.userId, it.movieId) && it.text.isNotBlank() }) { it.movieId },
            )
    }

    private fun rest(): List<Pair<String, Pair<Long, Long>>> {
        val items =
            data.collections.sumOf { c ->
                c.movieIds
                    .mapNotNull { titles[it] }
                    .distinct()
                    .size
            }
        val stagedItems = data.collections.sumOf { c -> c.movieIds.count { it in unmatched } }
        val history =
            data.fieldHistory.filter {
                it.className == "Movie" && it.objectId in movieIds && it.field != null
            }
        return listOf(
            "lists" to only(data.collections.size),
            "list items" to (items.toLong() to stagedItems.toLong()),
            "field history" to split(history) { it.objectId },
            "meme quotes" to only(data.memeQuotes.count { !it.quote.isNullOrBlank() }),
            "meme images" to only(data.memeImages.size),
            "unmatched titles" to only(unmatched.size),
        )
    }

    private fun known(
        user: Long?,
        movie: Long?,
    ) = user in userIds && movie in movieIds

    private fun only(count: Int) = count.toLong() to 0L

    /** (imported, staged for an unmatched movie). */
    private fun <T> split(
        rows: Collection<T>,
        movie: (T) -> Long?,
    ): Pair<Long, Long> =
        rows.count { movie(it) !in unmatched }.toLong() to rows.count { movie(it) in unmatched }.toLong()

    private companion object {
        val PERMISSIONS = setOf("ROLE_MOVIE", "ROLE_ADMIN")
        val DIGESTS = setOf("WEEKLY", "BIWEEKLY", "FORTNIGHTLY", "MONTHLY")
    }
}

/** The same counts read back from Postgres. */
internal object ReadBack {
    fun totals(dsl: DSLContext): Map<String, Long> {
        fun count(
            table: Table<*>,
            vararg where: Condition,
        ) = dsl.fetchCount(table, *where).toLong()
        val latest = RATING.LATEST.isTrue
        return mapOf(
            "users" to count(APP_USER),
            "permissions" to count(USER_PERMISSION),
            "e-mail digests" to count(USER_SETTING, USER_SETTING.DIGEST_INTERVAL.ne("off")),
            "group members" to count(GROUP_MEMBER),
            "group titles" to count(GROUP_TITLE),
            "title states" to count(TITLE_STATE),
            "want to see" to count(TITLE_STATE, TITLE_STATE.WANT_TO_SEE.isTrue),
            "latest scores" to count(RATING, latest, RATING.SCORE.isNotNull),
            "latest reviews" to count(RATING, latest, RATING.REVIEW.isNotNull),
            "rating history" to count(RATING, RATING.LATEST.isFalse),
            "answer history" to count(ANSWER_VERSION),
            "watches (undated)" to count(WATCH, WATCH.SOURCE.eq(ImportStore.SOURCE), WATCH.PRECISION.eq("none")),
            "comments" to count(COMMENT),
            "lists" to count(LIST),
            "list items" to count(LIST_ITEM),
            "field history" to count(FIELD_HISTORY, FIELD_HISTORY.SOURCE.eq(ImportStore.SOURCE)),
            "meme quotes" to count(MEME_QUOTE),
            "meme images" to count(MEME_IMAGE),
            "unmatched titles" to count(UNMATCHED_TITLE, UNMATCHED_TITLE.RESOLVED_TITLE_ID.isNull),
        ) + Seen.entries.associate { "answer ${it.answer}" to count(TITLE_STATE, TITLE_STATE.ANSWER.eq(it.answer)) }
    }

    fun perUser(dsl: DSLContext): Map<Long, Map<String, Long>> {
        val counts =
            Seen.entries.map {
                it.answer to
                    grouped(dsl, TITLE_STATE, TITLE_STATE.USER_ID, TITLE_STATE.ANSWER.eq(it.answer))
            } +
                listOf(
                    "scores" to grouped(dsl, RATING, RATING.USER_ID, RATING.LATEST.isTrue.and(RATING.SCORE.isNotNull)),
                    "reviews" to
                        grouped(
                            dsl,
                            RATING,
                            RATING.USER_ID,
                            RATING.LATEST.isTrue.and(RATING.REVIEW.isNotNull),
                        ),
                    "watches" to grouped(dsl, WATCH, WATCH.USER_ID, WATCH.SOURCE.eq(ImportStore.SOURCE)),
                    "want" to grouped(dsl, TITLE_STATE, TITLE_STATE.USER_ID, TITLE_STATE.WANT_TO_SEE.isTrue),
                )
        return counts
            .flatMap { (key, rows) -> rows.map { (user, n) -> Triple(user, key, n) } }
            .groupBy({ it.first }, { it.second to it.third })
            .mapValues { (_, pairs) -> pairs.toMap() }
    }

    private fun grouped(
        dsl: DSLContext,
        table: Table<*>,
        user: Field<Long>,
        where: Condition,
    ): Map<Long, Long> =
        dsl
            .select(user, DSL.count())
            .from(table)
            .where(where)
            .groupBy(user)
            .fetch()
            .associate { it.value1()!! to it.value2()!!.toLong() }
}
