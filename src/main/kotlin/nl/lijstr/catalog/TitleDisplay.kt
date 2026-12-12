package nl.lijstr.catalog

/** The two text languages we store per title, also the UI languages. */
enum class Lang(
    val code: String,
) {
    NL("nl"),
    EN("en"),
    ;

    companion object {
        fun of(code: String): Lang = entries.firstOrNull { it.code == code } ?: EN
    }
}

data class DisplayTitle(
    val displayTitle: String,
    val subtitle: String?,
)

/**
 * The original title is the primary title ("La Haine", "Druk"), with the title in the UI language
 * as subtitle when it differs. Non-Latin originals ("기생충") show the localised title instead (nl
 * for nl users when TMDB has one, else en) with the original as subtitle.
 */
object TitleDisplay {
    fun of(
        original: String,
        localized: Map<Lang, String?>,
        uiLang: Lang,
    ): DisplayTitle {
        val own = localized[uiLang]?.takeIf { it.isNotBlank() }
        if (isLatin(original)) {
            return DisplayTitle(original, own?.takeUnless { it.equals(original, ignoreCase = true) })
        }
        // A stored text equal to the original means TMDB has no translation in that language.
        val readable = listOfNotNull(own, localized[Lang.EN]).firstOrNull { it.isNotBlank() && it != original }
        return if (readable == null) {
            DisplayTitle(original, null)
        } else {
            DisplayTitle(readable, original)
        }
    }

    /** True when every letter is Latin script; digits, punctuation and accents don't count. */
    fun isLatin(text: String): Boolean =
        text.codePoints().allMatch { cp ->
            !Character.isLetter(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
        }
}
