package nl.lijstr.social.digest

import nl.lijstr.social.calculation.DigestInterval
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.feed.FeedItem
import java.util.Locale

/** Digest strings, NL and EN; `**x**` renders bold, values are escaped by the layout. */
class DigestTexts(
    private val en: Boolean,
) {
    val locale: Locale = if (en) Locale.ENGLISH else Locale.forLanguageTag("nl")
    val yoursHeading = pick("**Op jouw dingen**", "**On your things**")
    val behindHeading = pick("**Je loopt achter**", "**You're behind**")
    val groupHeading = pick("**Bij je groep**", "**In your group**")
    val button = pick("Open je inbox", "Open your inbox")
    val quiet = pick("Rustig: niks nieuws.", "Quiet times: nothing new.")

    fun hello(name: String) = pick("Hoi $name,", "Hi $name,")

    fun since(date: String) =
        pick(
            "Dit gebeurde er sinds $date. Hoe vaak pas je aan bij Instellingen.",
            "This happened since $date. Change how often in Settings.",
        )

    fun subject(interval: DigestInterval) =
        when (interval) {
            DigestInterval.WEEKLY -> pick("Je Lijstr van de afgelopen week", "Your Lijstr of the past week")
            DigestInterval.MONTHLY -> pick("Je Lijstr van de afgelopen maand", "Your Lijstr of the past month")
            else -> pick("Je Lijstr van de afgelopen 2 weken", "Your Lijstr of the past 2 weeks")
        }

    fun yours(
        kind: InboxKind,
        actor: String,
        title: String,
        emoji: String?,
    ): String? =
        when (kind) {
            InboxKind.REPLY -> {
                pick("**$actor** reageerde bij **$title**", "**$actor** replied on **$title**")
            }

            InboxKind.REACTION -> {
                pick(
                    "**$actor** ${emoji.orEmpty()} bij **$title**",
                    "**$actor** ${emoji.orEmpty()} on **$title**",
                )
            }

            InboxKind.MENTION -> {
                pick("**$actor** noemde je bij **$title**", "**$actor** mentioned you on **$title**")
            }

            InboxKind.WATCHED_WITH -> {
                pick(
                    "**$actor** keek **$title** met jou",
                    "**$actor** watched **$title** with you",
                )
            }

            else -> {
                null
            }
        }

    fun more(n: Int) = pick("en nog $n", "and $n more")

    fun behind(open: Int) =
        pick(
            "De groep zag **$open films** die jij nog niet invulde. Gezien of niet, het kost een tik.",
            "Your group saw **$open films** you haven't filled in yet. Seen or not, it's one tap.",
        )

    fun highlight(item: FeedItem): String {
        val actor = item.actor.displayName
        val title = item.title?.title.orEmpty()
        val others = (item.bundle?.actors?.size ?: 1) - 1
        val score =
            item.rating
                ?.s
                ?.let(::score)
                .orEmpty()
        return when {
            others > 0 -> {
                pick(
                    "**$actor** en $others anderen gaven **$title** een cijfer",
                    "**$actor** and $others others scored **$title**",
                )
            }

            item.kind == "review" -> {
                pick("**$actor** schreef over **$title**", "**$actor** wrote about **$title**")
            }

            item.kind == "show_finished" -> {
                pick("**$actor** keek **$title** uit", "**$actor** finished **$title**")
            }

            item.kind == "show_started" -> {
                pick("**$actor** begon aan **$title**", "**$actor** started **$title**")
            }

            else -> {
                pick("**$actor** gaf **$title** een $score", "**$actor** gave **$title** a $score")
            }
        }
    }

    fun added(n: Int) = pick("$n nieuw op de groepslijst", "$n new on the group list")

    fun series(shows: List<Pair<String, Int>>): String {
        val list = shows.joinToString(" · ") { (name, n) -> "$name ($n)" }
        return pick("**Series:** $list te kijken", "**Series:** $list to watch")
    }

    private fun score(value: Double): String {
        val text = if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()
        return if (en) text else text.replace('.', ',')
    }

    private fun pick(
        nl: String,
        english: String,
    ) = if (en) english else nl
}
