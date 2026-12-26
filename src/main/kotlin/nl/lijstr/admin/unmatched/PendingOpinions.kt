package nl.lijstr.admin.unmatched

import java.math.BigDecimal
import java.time.OffsetDateTime

/**
 * The opinions on an old movie that had no TMDB match, as the importer parked them in
 * `unmatched_title.pending` (JSON). Read back here when an admin picks the title.
 */
data class PendingOpinions(
    val groupTitle: PendingGroupTitle? = null,
    val states: List<PendingState> = emptyList(),
    val ratings: List<PendingRating> = emptyList(),
    val watches: List<PendingWatch> = emptyList(),
    val comments: List<PendingComment> = emptyList(),
    val listIds: List<Long> = emptyList(),
    val fieldHistory: List<PendingFieldHistory> = emptyList(),
    val answers: List<PendingAnswer> = emptyList(),
)

/** An older answer without a score or review. */
data class PendingAnswer(
    val userId: Long,
    val answer: String,
    val createdAt: OffsetDateTime? = null,
    val supersededAt: OffsetDateTime? = null,
)

data class PendingGroupTitle(
    val addedBy: Long? = null,
    val addedAt: OffsetDateTime? = null,
)

data class PendingState(
    val userId: Long,
    val answer: String,
    val wantToSee: Boolean,
    val answeredAt: OffsetDateTime? = null,
    val updatedAt: OffsetDateTime? = null,
)

data class PendingRating(
    val userId: Long,
    val score: BigDecimal? = null,
    val review: String? = null,
    val latest: Boolean,
    val createdAt: OffsetDateTime? = null,
    val supersededAt: OffsetDateTime? = null,
)

data class PendingWatch(
    val userId: Long,
    val createdAt: OffsetDateTime? = null,
)

data class PendingComment(
    val authorId: Long,
    val body: String,
    val createdAt: OffsetDateTime? = null,
)

data class PendingFieldHistory(
    val field: String,
    val oldValue: String? = null,
    val newValue: String? = null,
    val at: OffsetDateTime? = null,
)
