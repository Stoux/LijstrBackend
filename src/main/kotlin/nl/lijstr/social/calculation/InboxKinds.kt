package nl.lijstr.social.calculation

import com.fasterxml.jackson.annotation.JsonValue

/** The inbox tabs. */
enum class InboxSection(
    @get:JsonValue val code: String,
) {
    PLAYBACK("playback"),
    WITH("with"),
    YOURS("yours"),
    REMINDERS("reminders"),
    EPISODES("episodes"),
    GROUP("group"),
    ;

    companion object {
        fun of(code: String?): InboxSection? = entries.firstOrNull { it.code == code }
    }
}

/** An inbox item kind: its tab and the matrix row (trigger) that routes it. */
enum class InboxKind(
    @get:JsonValue val code: String,
    val section: InboxSection,
    val trigger: Trigger,
) {
    REPLY("reply", InboxSection.YOURS, Trigger.REPLY),
    REACTION("reaction", InboxSection.YOURS, Trigger.REACTION),
    MENTION("mention", InboxSection.YOURS, Trigger.MENTION),
    WATCHED_WITH("watched_with", InboxSection.WITH, Trigger.WATCHED_WITH),
    PLAYBACK("playback", InboxSection.PLAYBACK, Trigger.PLAYBACK),
    NEW_EPISODE("new_episode", InboxSection.EPISODES, Trigger.NEW_EPISODE),
    NEW_SEASON("new_season", InboxSection.EPISODES, Trigger.NEW_SEASON),
    REMINDER_QUIET("reminder_quiet", InboxSection.REMINDERS, Trigger.REMINDER),
    REMINDER_SEASON("reminder_season", InboxSection.REMINDERS, Trigger.REMINDER),
    BEHIND("behind", InboxSection.REMINDERS, Trigger.BEHIND),
    GROUP_MEMBER("group_member", InboxSection.GROUP, Trigger.GROUP_ACTIVITY),
    GROUP_TITLE_ADDED("group_title_added", InboxSection.GROUP, Trigger.GROUP_ACTIVITY),
    YIR_READY("yir_ready", InboxSection.GROUP, Trigger.YIR),
    ;

    companion object {
        fun of(code: String): InboxKind? = entries.firstOrNull { it.code == code }

        fun of(section: InboxSection): Set<InboxKind> = entries.filter { it.section == section }.toSet()
    }
}

/** How a bundle's people show: the newest few, then "+n". */
object InboxActors {
    const val SHOWN = 3

    /** [current] newest first; [actor] moves to the front once. */
    fun add(
        current: List<Long>,
        actor: Long?,
    ): List<Long> = if (actor == null) current else listOf(actor) + (current - actor)

    fun more(actors: List<Long>): Int = (actors.size - SHOWN).coerceAtLeast(0)
}
