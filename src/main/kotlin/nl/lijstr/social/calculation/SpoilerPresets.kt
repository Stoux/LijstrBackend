package nl.lijstr.social.calculation

import com.fasterxml.jackson.annotation.JsonValue

enum class SpoilerPreset(
    @get:JsonValue val code: String,
) {
    STRICT("strict"),
    NORMAL("normal"),
    NONE("none"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(code: String?): SpoilerPreset = entries.firstOrNull { it.code == code } ?: NORMAL
    }
}

/** Hidden (true) per level for one kind of content, past your progress. */
data class Levels(
    val show: Boolean,
    val season: Boolean,
    val episode: Boolean,
)

/** What a preset hides: the rows of the "Zelf instellen" table in Settings. */
data class SpoilerMatrix(
    val stills: Levels,
    val titles: Levels,
    val plots: Levels,
    val comments: Levels,
    val reactions: Levels,
    val ratings: Levels,
)

/** Streng / Normaal / Niks verbergen, as `settings.html` defines them; custom = your own matrix. */
object SpoilerPresets {
    private val SHOWN = Levels(show = false, season = false, episode = false)
    private val ALL = Levels(show = true, season = true, episode = true)
    private val BELOW_SHOW = Levels(show = false, season = true, episode = true)

    val NORMAL = SpoilerMatrix(BELOW_SHOW, BELOW_SHOW, BELOW_SHOW, ALL, SHOWN, SHOWN)
    val STRICT = SpoilerMatrix(ALL, ALL, ALL, ALL, BELOW_SHOW, BELOW_SHOW)
    val NONE = SpoilerMatrix(SHOWN, SHOWN, SHOWN, SHOWN, SHOWN, SHOWN)

    fun matrix(
        preset: SpoilerPreset,
        custom: SpoilerMatrix?,
    ): SpoilerMatrix =
        when (preset) {
            SpoilerPreset.STRICT -> STRICT
            SpoilerPreset.NORMAL -> NORMAL
            SpoilerPreset.NONE -> NONE
            SpoilerPreset.CUSTOM -> custom ?: NORMAL
        }

    /** A matrix someone set by hand: a preset again when it matches one exactly. */
    fun presetOf(matrix: SpoilerMatrix): SpoilerPreset =
        when (matrix) {
            STRICT -> SpoilerPreset.STRICT
            NORMAL -> SpoilerPreset.NORMAL
            NONE -> SpoilerPreset.NONE
            else -> SpoilerPreset.CUSTOM
        }
}
