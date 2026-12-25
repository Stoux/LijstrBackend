package nl.lijstr.opinions.calculation

/** One emoji on a review, comment or episode: how many, and whether you're one of them. */
data class Reaction(
    val emoji: String,
    val count: Int,
    val mine: Boolean,
)

/** Reaction rows for display and the bits of comment text the server understands. */
object Reactions {
    private const val EMOJI_MAX = 16

    /** The keycaps (1️⃣, #️⃣, *️⃣) and ℹ️, which aren't pictographs themselves. */
    private val KEYCAP = Regex("""[0-9#*]\uFE0F?\u20E3|\u2139\uFE0F?""")

    /** Two of these make a flag. */
    private val REGIONAL_INDICATORS = 0x1F1E6..0x1F1FF

    /** Skin tones, which the picker also offers on their own. */
    private val SKIN_TONES = 0x1F3FB..0x1F3FF
    private val MENTION = Regex("""(?<![\w@])@([A-Za-z0-9._-]{2,32})""")

    /** The fixed row first in its own order, then free picks by count; only used emoji show. */
    fun summarize(
        rows: List<Pair<Long, String>>,
        viewer: Long?,
    ): List<Reaction> =
        rows
            .groupBy({ it.second }, { it.first })
            .map { (emoji, users) -> Reaction(emoji, users.size, viewer != null && viewer in users) }
            .sortedWith(compareBy<Reaction> { rank(it.emoji) }.thenByDescending { it.count }.thenBy { it.emoji })

    private fun rank(emoji: String): Int =
        SeasonScores.FIXED_REACTIONS.indexOf(emoji).takeIf { it >= 0 } ?: Int.MAX_VALUE

    /** One emoji (or a short ZWJ sequence): a pictograph or flag and no letters or digits, keycaps aside. */
    fun isEmoji(text: String): Boolean =
        text.isNotBlank() && text.length <= EMOJI_MAX &&
            (
                KEYCAP.matches(text) ||
                    (text.none { it.isLetterOrDigit() } && text.codePoints().anyMatch(::pictographic))
            )

    private fun pictographic(codePoint: Int) =
        Character.isExtendedPictographic(codePoint) || codePoint in REGIONAL_INDICATORS || codePoint in SKIN_TONES

    /** `@username` tokens in a comment or review, lower-cased; an e-mail address isn't one. */
    fun mentions(body: String): Set<String> =
        MENTION.findAll(body).map { it.groupValues[1].trimEnd('.').lowercase() }.toSet()
}
