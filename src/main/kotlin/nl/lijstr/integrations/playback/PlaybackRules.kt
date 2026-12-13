package nl.lijstr.integrations.playback

import java.time.Duration
import java.time.Instant

/** What to do with one finished playback for a known user and title. */
sealed interface PlaybackDecision {
    /** Already seen through another path (webhook and poll, a manual log). */
    data class Skip(
        val reason: String,
    ) : PlaybackDecision

    /** Start a suggestion for this title. */
    data object New : PlaybackDecision

    /** Add to the user's open suggestion for this title (a binge becomes one suggestion). */
    data class Join(
        val suggestionId: Long,
    ) : PlaybackDecision
}

/** What we already know about this user and title when a playback comes in. */
data class PlaybackContext(
    /** Earlier recorded plays of the same server item by this user on this connection. */
    val earlierPlays: List<Instant>,
    /** The user's dated watches of this movie or episode. */
    val watches: List<Instant>,
    /** Their open playback suggestion for this title from this connection. */
    val openSuggestion: OpenSuggestion?,
)

data class OpenSuggestion(
    val id: Long,
    val episodeIds: List<Long>,
)

/**
 * The suggestion rules. Only finished plays count (scrobble, or stop at 90 %). The same item played
 * again within [WINDOW] is the same viewing (webhook and poll both report it, or a resumed stop);
 * a watch the user logged themselves within the window means it's known.
 */
object PlaybackRules {
    const val FINISHED_SHARE = 0.9
    val WINDOW: Duration = Duration.ofHours(24)

    /** Scrobbled or marked played, else at least 90 % of the runtime. */
    fun finished(
        playedToCompletion: Boolean?,
        positionTicks: Long?,
        runtimeTicks: Long?,
    ): Boolean =
        playedToCompletion == true ||
            (
                positionTicks != null && runtimeTicks != null && runtimeTicks > 0 &&
                    positionTicks.toDouble() / runtimeTicks >= FINISHED_SHARE
            )

    fun decide(
        playedAt: Instant,
        context: PlaybackContext,
    ): PlaybackDecision =
        when {
            context.earlierPlays.any { near(it, playedAt) } -> PlaybackDecision.Skip("same playback")

            context.watches.any { near(it, playedAt) } -> PlaybackDecision.Skip("already logged")

            // A movie suggestion stays one; for shows the episode joins the open batch.
            context.openSuggestion != null -> PlaybackDecision.Join(context.openSuggestion.id)

            else -> PlaybackDecision.New
        }

    /** The episode list after adding one, in order, without doubles. */
    fun join(
        episodeIds: List<Long>,
        episodeId: Long?,
    ): List<Long> = if (episodeId == null || episodeId in episodeIds) episodeIds else episodeIds + episodeId

    private fun near(
        a: Instant,
        b: Instant,
    ) = Duration.between(a, b).abs() <= WINDOW
}
