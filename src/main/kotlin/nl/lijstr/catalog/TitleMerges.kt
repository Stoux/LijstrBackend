package nl.lijstr.catalog

import nl.lijstr.platform.jooq.Tables.TITLE_MERGE
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

/**
 * Merged duplicates (admin "Titels"). The dropped title stays as a row, out of search, so old links
 * still lead somewhere: [redirect] gives the title that lives on.
 */
@Service
class TitleMerges(
    private val db: DSLContext,
    private val clock: Clock,
) {
    /** The kept title for a merged-away id (following merges of merges), null for a live one. */
    fun redirect(titleId: Long): Long? {
        val seen = mutableSetOf(titleId)
        val chain = generateSequence(titleId) { id -> kept(id)?.takeIf { seen.add(it) } }
        return chain.last().takeIf { it != titleId }
    }

    fun isMerged(titleId: Long): Boolean = kept(titleId) != null

    /** [moved] is the admin's record of what moved, for undo. */
    fun record(
        droppedId: Long,
        keptId: Long,
        moved: String,
        by: Long?,
    ) {
        db
            .insertInto(TITLE_MERGE)
            .set(TITLE_MERGE.DROPPED_ID, droppedId)
            .set(TITLE_MERGE.KEPT_ID, keptId)
            .set(TITLE_MERGE.MOVED, JSONB.valueOf(moved))
            .set(TITLE_MERGE.MERGED_BY, by)
            .set(TITLE_MERGE.MERGED_AT, OffsetDateTime.now(clock))
            .execute()
    }

    /** The record of what moved, when [droppedId] was merged away. */
    fun moved(droppedId: Long): String? =
        db
            .select(
                TITLE_MERGE.MOVED,
            ).from(TITLE_MERGE)
            .where(TITLE_MERGE.DROPPED_ID.eq(droppedId))
            .fetchOne(TITLE_MERGE.MOVED)
            ?.data()

    fun remove(droppedId: Long) {
        db.deleteFrom(TITLE_MERGE).where(TITLE_MERGE.DROPPED_ID.eq(droppedId)).execute()
    }

    private fun kept(titleId: Long): Long? =
        db
            .select(
                TITLE_MERGE.KEPT_ID,
            ).from(TITLE_MERGE)
            .where(TITLE_MERGE.DROPPED_ID.eq(titleId))
            .fetchOne(TITLE_MERGE.KEPT_ID)
}
