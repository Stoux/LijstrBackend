package nl.lijstr.opinions.write

import nl.lijstr.opinions.RatingSaved
import nl.lijstr.opinions.comment.Feedback
import nl.lijstr.opinions.comment.FeedbackTarget
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/** After a score or review is stored: the people it @-mentions, and the event about it. */
@Component
class RatingEvents(
    private val feedback: Feedback,
    private val events: ApplicationEventPublisher,
) {
    /** [season]: effective number, null for the title itself. */
    fun saved(
        userId: Long,
        titleId: Long,
        season: Int?,
        saved: SavedRating,
    ) {
        val record = saved.record
        val mentioned =
            feedback.mention(userId, FeedbackTarget.RATING, record.id, record.review.orEmpty(), saved.replaces)
        events.publishEvent(
            RatingSaved(
                userId,
                titleId,
                season,
                record.id,
                record.score?.toDouble(),
                !record.review.isNullOrBlank(),
                saved.fresh,
                mentioned,
            ),
        )
    }
}
