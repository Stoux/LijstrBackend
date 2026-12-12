package nl.lijstr.integrations

/**
 * A media server playback became a new "Gezien?" suggestion for [userId] (the inbox item), sent
 * after it's stored. Not sent when the connection auto-logs (that's confirmed at once), nor when a
 * later play joins the open suggestion: [episodeIds] is what it started with, the suggestion itself
 * (`seen_suggestion` [suggestionId]) has the current list. Empty for a film.
 */
data class PlaybackSuggested(
    val userId: Long,
    val suggestionId: Long,
    val titleId: Long,
    val episodeIds: List<Long>,
)
