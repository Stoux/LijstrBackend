package nl.lijstr.admin.titles

import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue

/** What moved in one table: the moved rows' keys as they are now, and the rows that had to go. */
data class MovedTable(
    val table: String,
    val column: String,
    val pk: List<String>,
    val moved: List<List<Any?>>,
    /** Whole rows as JSON, dropped because `keep` already had one with the same key. */
    val deleted: List<String>,
)

/** Everything a merge changed, enough to undo it exactly. */
data class MergeRecord(
    val keep: Long,
    val drop: Long,
    val tables: List<MovedTable>,
    /** Ratings that stopped being someone's latest because the other title had a newer one. */
    val superseded: List<Long>,
    /** Whose opinions or watches moved. */
    val users: List<Long>,
    /** `keep`'s answers as they were before the other title's answer was combined in (JSON rows). */
    val answers: List<String> = emptyList(),
)

/**
 * Moves every row pointing at a title, in every table outside the catalog's own metadata, from
 * `drop` to `keep`: answers, ratings, comments, watches, lists, group lists, playbacks, movie nights,
 * prefs, and whatever user data comes later. Answers on both are combined first; any other row that
 * can't move (same person, same unique key) is dropped: `keep` wins. Runs inside the caller's
 * transaction.
 */
@Component
class TitleMerger(
    private val db: DSLContext,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val json = jacksonObjectMapper()

    fun merge(
        keep: Long,
        drop: Long,
    ): MergeRecord {
        val superseded = supersedeOlderRatings(keep, drop)
        val answers = combineAnswers(keep, drop)
        val users = mutableSetOf<Long>()
        val tables =
            references().mapNotNull { (table, column) ->
                val pk = primaryKey(table)
                val rows = rows(table, column, drop)
                if (rows.isEmpty()) return@mapNotNull null
                val moved = mutableListOf<List<Any?>>()
                val deleted = mutableListOf<String>()
                rows.forEach { (raw, row) ->
                    (row["user_id"] as? Number)?.let { users += it.toLong() }
                    val key = pk.map { row[it] }
                    if (move(table, column, pk, key, keep)) {
                        moved += pk.map { if (it == column) keep else row[it] }
                    } else {
                        db.deleteFrom(DSL.table(DSL.name(table))).where(match(pk, key)).execute()
                        deleted += raw
                    }
                }
                MovedTable(table, column, pk, moved, deleted)
            }
        return MergeRecord(keep, drop, tables, superseded, users.sorted(), answers)
    }

    /**
     * Someone answered both: seen wins (yes > unsure > no > none), Wil zien stays when either had it
     * and the result isn't seen. Written on `keep`'s row; the other row is then dropped as a clash.
     * Returns `keep`'s rows as they were.
     */
    private fun combineAnswers(
        keep: Long,
        drop: Long,
    ): List<String> {
        val both =
            db
                .selectFrom(TITLE_STATE)
                .where(TITLE_STATE.TITLE_ID.`in`(keep, drop))
                .fetch()
                .groupBy { it.userId!! }
                .filterValues { it.size > 1 }
        return both.values.map { rows ->
            val mine = rows.first { it.titleId == keep }
            val answer = rows.maxBy { ANSWER_RANK.indexOf(it.answer) }.answer!!
            val before =
                db
                    .select(DSL.field("row_to_json(t)::text", String::class.java))
                    .from(TITLE_STATE.`as`("t"))
                    .where(
                        DSL.field(DSL.name("t", "user_id")).eq(mine.userId),
                        DSL.field(DSL.name("t", "title_id")).eq(keep),
                    ).fetchSingle()
                    .value1()!!
            db
                .update(TITLE_STATE)
                .set(TITLE_STATE.ANSWER, answer)
                .set(TITLE_STATE.WANT_TO_SEE, answer != YES && rows.any { it.wantToSee == true })
                .set(TITLE_STATE.ANSWERED_AT, rows.mapNotNull { it.answeredAt }.minOrNull())
                .where(TITLE_STATE.USER_ID.eq(mine.userId), TITLE_STATE.TITLE_ID.eq(keep))
                .execute()
            before
        }
    }

    /** Puts everything back: rows move back, dropped rows return, ratings are latest again. */
    fun unmerge(record: MergeRecord) {
        record.tables.forEach { t ->
            t.moved.forEach { key ->
                db
                    .update(DSL.table(DSL.name(t.table)))
                    .set(DSL.field(DSL.name(t.column), Long::class.java), record.drop)
                    .where(match(t.pk, key))
                    .execute()
            }
            t.deleted.forEach { row ->
                db.execute(
                    "insert into {0} select * from json_populate_record(null::{0}, {1}::json)",
                    DSL.name(t.table),
                    DSL.value(row),
                )
            }
        }
        record.answers.forEach { row ->
            db.execute(
                """
                update title_state t set answer = j.answer, want_to_see = j.want_to_see, answered_at = j.answered_at
                from json_populate_record(null::title_state, {0}::json) j
                where t.user_id = j.user_id and t.title_id = j.title_id
                """.trimIndent(),
                DSL.value(row),
            )
        }
        if (record.superseded.isNotEmpty()) {
            db
                .update(RATING)
                .set(RATING.LATEST, true)
                .setNull(RATING.SUPERSEDED_AT)
                .where(RATING.ID.`in`(record.superseded))
                .execute()
        }
    }

    fun read(record: String): MergeRecord = json.readValue(record)

    fun write(record: MergeRecord): String = json.writeValueAsString(record)

    /**
     * Both rated: the newer stays latest, the older becomes an earlier rating. Returns the ids that
     * stopped being latest.
     */
    private fun supersedeOlderRatings(
        keep: Long,
        drop: Long,
    ): List<Long> {
        val latest =
            db
                .selectFrom(RATING)
                .where(RATING.TITLE_ID.`in`(keep, drop), RATING.LATEST.isTrue, RATING.SEASON_ID.isNull)
                .fetch()
                .groupBy { it.userId!! }
                .filterValues { it.size > 1 }
        return latest.values.flatMap { both ->
            val newest = both.maxWith(compareBy({ it.createdAt }, { it.id }))
            both.filter { it.id != newest.id }.map { older ->
                db
                    .update(RATING)
                    .set(RATING.LATEST, false)
                    .set(RATING.SUPERSEDED_AT, newest.createdAt)
                    .where(RATING.ID.eq(older.id))
                    .execute()
                older.id!!
            }
        }
    }

    /** Moves one row, inside a savepoint so a unique clash doesn't spoil the transaction. */
    private fun move(
        table: String,
        column: String,
        pk: List<String>,
        key: List<Any?>,
        keep: Long,
    ): Boolean =
        db.connectionResult { c ->
            val savepoint = c.setSavepoint()
            try {
                db
                    .update(DSL.table(DSL.name(table)))
                    .set(DSL.field(DSL.name(column), Long::class.java), keep)
                    .where(match(pk, key))
                    .execute()
                c.releaseSavepoint(savepoint)
                true
            } catch (e: DataIntegrityViolationException) {
                log.debug("Row in {} can't move, keep has one", table, e)
                c.rollback(savepoint)
                false
            }
        }

    private fun rows(
        table: String,
        column: String,
        titleId: Long,
    ): List<Pair<String, Map<String, Any?>>> =
        db
            .select(DSL.field("row_to_json(t)::text", String::class.java))
            .from(DSL.table(DSL.name(table)).`as`("t"))
            .where(DSL.field(DSL.name("t", column), Long::class.java).eq(titleId))
            .fetch()
            .map { r -> r.value1()!!.let { it to json.readValue<Map<String, Any?>>(it) } }

    private fun match(
        pk: List<String>,
        key: List<Any?>,
    ): Condition = DSL.and(pk.zip(key).map { (c, v) -> DSL.field(DSL.name(c)).eq(v) })

    /** Every (table, column) with a foreign key to `title`, minus the catalog's own metadata. */
    private fun references(): List<Pair<String, String>> =
        db
            .fetch(
                """
                select tc.table_name, kcu.column_name
                from information_schema.table_constraints tc
                join information_schema.key_column_usage kcu
                  on kcu.constraint_name = tc.constraint_name and kcu.table_schema = tc.table_schema
                join information_schema.constraint_column_usage ccu
                  on ccu.constraint_name = tc.constraint_name and ccu.table_schema = tc.table_schema
                where tc.constraint_type = 'FOREIGN KEY' and tc.table_schema = current_schema()
                  and ccu.table_name = 'title' and ccu.column_name = 'id'
                order by tc.table_name, kcu.column_name
                """.trimIndent(),
            ).map { it.get(0, String::class.java) to it.get(1, String::class.java) }
            .filter { it.first !in CATALOG }

    private fun primaryKey(table: String): List<String> =
        db
            .fetch(
                """
                select kcu.column_name
                from information_schema.table_constraints tc
                join information_schema.key_column_usage kcu
                  on kcu.constraint_name = tc.constraint_name and kcu.table_schema = tc.table_schema
                where tc.constraint_type = 'PRIMARY KEY' and tc.table_schema = current_schema() and tc.table_name = ?
                order by kcu.ordinal_position
                """.trimIndent(),
                table,
            ).map { it.get(0, String::class.java) }

    private companion object {
        const val YES = "yes"

        /** Weakest first: seen wins. */
        val ANSWER_RANK = listOf("none", "no", "unsure", YES)

        /** Metadata that belongs to each title itself; the kept title has its own. */
        val CATALOG =
            setOf(
                "title_text",
                "title_genre",
                "credit",
                "video",
                "title_provider",
                "title_network",
                "score_history",
                "field_history",
                "season",
                "episode",
                "episode_order_entry",
                "episode_order_season",
                "episode_order_suggestion",
                "title_merge",
                "duplicate_dismissal",
            )
    }
}
