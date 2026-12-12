package nl.lijstr.identity

import nl.lijstr.platform.jooq.Tables.REVIEWER_PIN
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** The reviewers someone pinned as list columns, in their order. */
@Service
class ReviewerPins(
    private val db: org.jooq.DSLContext,
) {
    fun of(userId: Long): List<Long> =
        db
            .select(REVIEWER_PIN.REVIEWER_ID)
            .from(REVIEWER_PIN)
            .where(REVIEWER_PIN.USER_ID.eq(userId))
            .orderBy(REVIEWER_PIN.POSITION)
            .fetch(REVIEWER_PIN.REVIEWER_ID)

    @Transactional
    fun replace(
        userId: Long,
        reviewerIds: List<Long>,
    ) {
        db.deleteFrom(REVIEWER_PIN).where(REVIEWER_PIN.USER_ID.eq(userId)).execute()
        reviewerIds.distinct().filter { it != userId }.forEachIndexed { position, reviewer ->
            db
                .insertInto(REVIEWER_PIN)
                .set(REVIEWER_PIN.USER_ID, userId)
                .set(REVIEWER_PIN.REVIEWER_ID, reviewer)
                .set(REVIEWER_PIN.POSITION, position.toShort())
                .execute()
        }
    }
}
