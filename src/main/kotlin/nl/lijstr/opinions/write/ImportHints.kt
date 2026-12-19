package nl.lijstr.opinions.write

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.platform.jooq.Tables.IMPORT_HINT
import org.jooq.DSLContext
import org.springframework.stereotype.Repository

/**
 * An imported line too old to lead, shown as one card until you score ("In 2014: t/m S3 · ++"):
 * never your answer, progress, score or review.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ImportHint(
    /** `site_2014` */
    val source: String,
    /** The symbol score as the old site showed it, e.g. `++`. */
    val hint: String?,
    /** Where the score input starts. */
    val startScore: Double?,
    /** `yes` / `no` */
    val seen: String? = null,
    /** `all`, `upto` (seasons 1..[upto]), `tv` or `unsure` */
    val progress: String? = null,
    val upto: Int? = null,
    /** The show's season count back then. */
    val seasons: Int? = null,
    val comment: String? = null,
)

@Repository
class ImportHints(
    private val db: DSLContext,
) {
    /** Per title who had seen it according to the import. */
    fun seenBy(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Long, Set<Long>> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .selectDistinct(IMPORT_HINT.TITLE_ID, IMPORT_HINT.USER_ID)
                .from(IMPORT_HINT)
                .where(IMPORT_HINT.TITLE_ID.`in`(titleIds), IMPORT_HINT.USER_ID.`in`(userIds))
                .and(IMPORT_HINT.SEEN.eq("yes"))
                .fetchGroups(IMPORT_HINT.TITLE_ID, IMPORT_HINT.USER_ID)
                .mapValues { it.value.toSet() }
        }

    fun of(
        userId: Long,
        titleIds: Collection<Long>,
    ): Map<Long, ImportHint> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .selectFrom(IMPORT_HINT)
                .where(IMPORT_HINT.USER_ID.eq(userId), IMPORT_HINT.TITLE_ID.`in`(titleIds))
                .orderBy(IMPORT_HINT.CREATED_AT.desc())
                .fetch()
                .groupBy { it.titleId }
                .mapValues { (_, rows) ->
                    rows.first().let {
                        ImportHint(
                            source = it.source,
                            hint = it.hint,
                            startScore = it.startScore?.toDouble(),
                            seen = it.seen,
                            progress = it.progress,
                            upto = it.uptoSeason?.toInt(),
                            seasons = it.seasons?.toInt(),
                            comment = it.comment,
                        )
                    }
                }
        }
}
