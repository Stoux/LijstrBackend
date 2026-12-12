package nl.lijstr.social.inbox

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserSettings
import nl.lijstr.social.calculation.Channels
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.calculation.NotifyMatrix
import nl.lijstr.social.live.Live
import nl.lijstr.social.push.Push
import nl.lijstr.social.push.PushMessage
import org.springframework.stereotype.Service
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper

/** Routes a notice through the person's matrix: inbox (and so the digest), live badge, push. */
@Service
class Notifier(
    private val store: InboxStore,
    private val settings: UserSettings,
    private val push: Push,
    private val live: Live,
    private val users: UserDirectory,
    private val catalog: Catalog,
    private val json: JsonMapper,
) {
    fun notify(notice: Notice) {
        if (notice.once && notice.bundleKey?.let { store.told(notice.userId, it) } == true) return
        val channels = channels(notice.userId, notice.kind)
        // A once-notice is always stored (hidden when inbox is off) to remember it was told.
        if (channels.inbox || channels.digest || notice.once) store.write(notice, channels)
        if (channels.inbox) live.badge(notice.userId) { store.badge(notice.userId) }
        if (channels.push) push.send(notice.userId, message(notice))
    }

    fun matrix(userId: Long): Map<String, Channels>? =
        settings.social(userId).notifyMatrix?.let { json.readValue(it, MATRIX_TYPE) }

    private fun channels(
        userId: Long,
        kind: InboxKind,
    ): Channels = NotifyMatrix.route(kind.trigger, NotifyMatrix.resolve(matrix(userId)), push.hasDevice(userId))

    private fun message(notice: Notice): PushMessage {
        val lang = users.uiLang(notice.userId)
        val actor = notice.actor?.let { users.refs(listOf(it)).firstOrNull()?.displayName }.orEmpty()
        val title = notice.titleId?.let { catalog.listMeta(listOf(it), Lang.of(lang)).titles[it]?.title }.orEmpty()
        val (heading, body) = PushTexts.of(notice.kind, lang == "en", actor, title, notice.ref["emoji"] as? String)
        return PushMessage(heading, body, "/inbox", notice.bundleKey ?: notice.kind.code)
    }

    private companion object {
        val MATRIX_TYPE = object : TypeReference<Map<String, Channels>>() {}
    }
}

/** Push notification text, NL and EN. */
object PushTexts {
    fun of(
        kind: InboxKind,
        en: Boolean,
        actor: String,
        title: String,
        emoji: String?,
    ): Pair<String, String> {
        val (nl, english) =
            when (kind) {
                InboxKind.REPLY -> "$actor reageerde" to "$actor replied"
                InboxKind.REACTION -> "$actor reageerde met ${emoji.orEmpty()}" to "$actor reacted ${emoji.orEmpty()}"
                InboxKind.MENTION -> "$actor noemde je" to "$actor mentioned you"
                InboxKind.WATCHED_WITH -> "$actor keek met jou" to "$actor watched with you"
                InboxKind.PLAYBACK -> "Gezien?" to "Watched it?"
                InboxKind.NEW_EPISODE -> "Nieuwe aflevering" to "New episode"
                InboxKind.NEW_SEASON -> "Nieuw seizoen" to "New season"
                InboxKind.REMINDER_QUIET, InboxKind.REMINDER_SEASON -> "Even checken" to "Quick check"
                InboxKind.BEHIND -> "Je loopt achter" to "You're behind"
                InboxKind.GROUP_MEMBER -> "$actor zit nu in je groep" to "$actor joined your group"
                InboxKind.GROUP_TITLE_ADDED -> "$actor zette iets op de groepslijst" to "$actor added to the group list"
                InboxKind.YIR_READY -> "Je jaar staat klaar" to "Your year in review is ready"
            }
        return (if (en) english else nl).trim() to title
    }
}
