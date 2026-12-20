package nl.lijstr.opinions

/** A score or review was saved; [fresh] = a new version (first time, or after a rewatch), not an edit. */
data class RatingSaved(
    val userId: Long,
    val titleId: Long,
    /** Effective season number for a season rating, null for the title. */
    val season: Int?,
    val ratingId: Long,
    val score: Double?,
    val review: Boolean,
    val fresh: Boolean,
    /** The people newly @-mentioned in the review. */
    val mentioned: Set<Long>,
)

/** A comment was posted or edited; [mentioned] = the people newly @-mentioned by it. */
data class CommentPosted(
    val commentId: Long,
    val authorId: Long,
    val titleId: Long,
    val episodeId: Long?,
    /** Whose entry (review) it replies to. */
    val onUserId: Long?,
    /** The author of the discussion comment it answers. */
    val parentAuthorId: Long?,
    val mentioned: Set<Long>,
    /** False for an edit: only new mentions notify then. */
    val new: Boolean,
)

/** An emoji reaction on someone's review, comment or (as yours) an episode. */
data class ReactionAdded(
    val userId: Long,
    /** rating, comment or episode. */
    val target: String,
    val targetId: Long,
    val emoji: String,
    /** Whose thing it is; null for episodes. */
    val ownerId: Long?,
    val titleId: Long,
)

/** Episodes checked in (dated), in one go. */
data class EpisodesWatched(
    val userId: Long,
    val titleId: Long,
    val episodeIds: List<Long>,
    val rewatch: Boolean,
)

/** Started (first episode), finished (last aired episode of an ended show) or stopped a show. */
data class ShowStatusChanged(
    val userId: Long,
    val titleId: Long,
    /** started, finished or stopped. */
    val change: String,
)

/** Put on your Wil zien. */
data class WishAdded(
    val userId: Long,
    val titleId: Long,
)

/** A watch logged on a film you had already seen. Episode rewatches come as [EpisodesWatched]. */
data class TitleRewatched(
    val userId: Long,
    val titleId: Long,
)

/**
 * The daily series check found something for someone: `new_episode`, `new_season`,
 * `reminder_quiet` (stopped at [episodeId]?) or `reminder_season` ([season] done, no score).
 * [key] is the same every day for the same thing, so it's told once.
 */
data class SeriesNudge(
    val userId: Long,
    val titleId: Long,
    val kind: String,
    val episodeId: Long?,
    val season: Int?,
    val key: String,
)

/** Weekly: [open] titles wait for an answer in your groups ([titleIds]: the newest few). */
data class BehindNudge(
    val userId: Long,
    val open: Int,
    val titleIds: List<Long>,
    val key: String,
)
