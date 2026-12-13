package nl.lijstr.importer.site2014

import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.IMPORT_HINT
import org.jooq.DSLContext
import java.time.OffsetDateTime

/** What happened to one kind of row: written, or left alone because v3 already had one. */
data class Tally2014(
    var written: Int = 0,
    var kept: Int = 0,
) {
    fun count(wrote: Boolean) {
        if (wrote) written++ else kept++
    }
}

/**
 * Writes one planned line as a hint card, the show on the group list once. Only where there's none
 * yet, so a re-run is a no-op.
 */
class Site2014Writer(
    private val db: DSLContext,
) {
    val hints = Tally2014()
    val listed = Tally2014()

    /** Puts the show on the group's list; [by] is the first person with a 2014 line on it. */
    fun list(
        groupId: Long,
        titleId: Long,
        by: Long?,
        at: OffsetDateTime,
    ) = listed.count(
        db
            .insertInto(GROUP_TITLE)
            .set(GROUP_TITLE.GROUP_ID, groupId)
            .set(GROUP_TITLE.TITLE_ID, titleId)
            .set(GROUP_TITLE.ADDED_BY, by)
            .set(GROUP_TITLE.ADDED_AT, at)
            .onConflictDoNothing()
            .execute() == 1,
    )

    fun write(
        userId: Long,
        titleId: Long,
        plan: Plan2014,
        at: OffsetDateTime,
    ) {
        if (plan.empty) return
        hints.count(
            db
                .insertInto(IMPORT_HINT)
                .set(IMPORT_HINT.USER_ID, userId)
                .set(IMPORT_HINT.TITLE_ID, titleId)
                .set(IMPORT_HINT.SOURCE, SOURCE)
                .set(IMPORT_HINT.HINT, plan.hint)
                .set(IMPORT_HINT.START_SCORE, plan.startScore)
                .set(IMPORT_HINT.SEEN, plan.seen)
                .set(IMPORT_HINT.PROGRESS, plan.progress)
                .set(IMPORT_HINT.UPTO_SEASON, plan.upto?.toShort())
                .set(IMPORT_HINT.SEASONS, plan.seasons?.toShort())
                .set(IMPORT_HINT.COMMENT, plan.comment)
                .set(IMPORT_HINT.CREATED_AT, at)
                .onConflictDoNothing()
                .execute() == 1,
        )
    }

    companion object {
        const val SOURCE = "site_2014"
    }
}
