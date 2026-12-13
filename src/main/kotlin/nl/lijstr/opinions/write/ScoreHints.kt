package nl.lijstr.opinions.write

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.platform.jooq.Tables.SCORE_HINT
import org.jooq.DSLContext
import org.springframework.stereotype.Repository

/** A nudge for "Nog een cijfer" from an import without a real score: "In 2014: ++". Never a score. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ScoreHint(
    /** `site_2014` */
    val source: String,
    /** As the old site showed it, e.g. `++`. */
    val hint: String,
    /** Where the score input starts. */
    val startScore: Double?,
)

@Repository
class ScoreHints(
    private val db: DSLContext,
) {
    fun of(
        userId: Long,
        titleIds: Collection<Long>,
    ): Map<Long, ScoreHint> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .selectFrom(SCORE_HINT)
                .where(SCORE_HINT.USER_ID.eq(userId), SCORE_HINT.TITLE_ID.`in`(titleIds))
                .orderBy(SCORE_HINT.CREATED_AT.desc())
                .fetch()
                .groupBy { it.titleId }
                .mapValues { (_, rows) ->
                    rows.first().let { ScoreHint(it.source, it.hint, it.startScore?.toDouble()) }
                }
        }
}
