package nl.lijstr.identity

import nl.lijstr.platform.jooq.Tables.FAVOURITE
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Someone's picked Favorieten, up to [MAX] titles in slot order. */
@Service
class Favourites(
    private val db: DSLContext,
) {
    fun of(userId: Long): List<Long> =
        db
            .select(FAVOURITE.TITLE_ID)
            .from(FAVOURITE)
            .where(FAVOURITE.USER_ID.eq(userId))
            .orderBy(FAVOURITE.SLOT)
            .fetch(FAVOURITE.TITLE_ID)

    /** Replaces all picks; [titleIds] in slot order, already checked. */
    @Transactional
    fun replace(
        userId: Long,
        titleIds: List<Long>,
    ) {
        require(titleIds.size <= MAX)
        db.deleteFrom(FAVOURITE).where(FAVOURITE.USER_ID.eq(userId)).execute()
        titleIds.forEachIndexed { i, titleId ->
            db
                .insertInto(FAVOURITE)
                .set(FAVOURITE.USER_ID, userId)
                .set(FAVOURITE.SLOT, (i + 1).toShort())
                .set(FAVOURITE.TITLE_ID, titleId)
                .execute()
        }
    }

    companion object {
        const val MAX = 4
    }
}
