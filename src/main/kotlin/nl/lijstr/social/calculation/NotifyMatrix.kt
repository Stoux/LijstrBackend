package nl.lijstr.social.calculation

import com.fasterxml.jackson.annotation.JsonValue

/** Where a notification goes. */
data class Channels(
    val inbox: Boolean,
    val digest: Boolean,
    val push: Boolean,
)

/** Every row of "Meldingen" in Settings, with the defaults from `settings.html`. */
enum class Trigger(
    @get:JsonValue val code: String,
    val defaults: Channels,
) {
    REPLY("reply", Channels(inbox = true, digest = true, push = true)),
    REACTION("reaction", Channels(inbox = true, digest = false, push = false)),
    MENTION("mention", Channels(inbox = true, digest = true, push = true)),
    WATCHED_WITH("watched_with", Channels(inbox = true, digest = false, push = true)),
    NEW_EPISODE("new_episode", Channels(inbox = true, digest = false, push = true)),
    NEW_SEASON("new_season", Channels(inbox = true, digest = true, push = false)),
    REMINDER("reminder", Channels(inbox = true, digest = true, push = false)),
    BEHIND("behind", Channels(inbox = true, digest = true, push = true)),
    PLAYBACK("playback", Channels(inbox = true, digest = false, push = true)),
    GROUP_ACTIVITY("group_activity", Channels(inbox = true, digest = true, push = false)),
    YIR("yir", Channels(inbox = true, digest = true, push = true)),
    ;

    companion object {
        fun of(code: String): Trigger? = entries.firstOrNull { it.code == code }
    }
}

/** The per-user matrix: stored as overrides on the defaults, so new triggers get their defaults. */
object NotifyMatrix {
    fun resolve(stored: Map<String, Channels>?): Map<Trigger, Channels> =
        Trigger.entries.associateWith { stored?.get(it.code) ?: it.defaults }

    /** Only what differs from the defaults is kept, unknown codes are dropped. */
    fun overrides(matrix: Map<String, Channels>): Map<String, Channels> =
        matrix.filter { (code, channels) -> Trigger.of(code)?.defaults?.let { it != channels } ?: false }

    /**
     * What one notification does for one person. Push needs a device; an item is kept when the
     * inbox or the digest wants it (the digest reads items, hidden from the inbox when that's off).
     */
    fun route(
        trigger: Trigger,
        matrix: Map<Trigger, Channels>,
        hasDevice: Boolean,
    ): Channels {
        val channels = matrix[trigger] ?: trigger.defaults
        return channels.copy(push = channels.push && hasDevice)
    }
}
