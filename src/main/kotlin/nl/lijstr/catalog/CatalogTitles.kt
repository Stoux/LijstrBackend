package nl.lijstr.catalog

import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import java.math.BigDecimal

/** A title as lists and cards show it, texts in one UI language. */
data class TitleSummary(
    val id: Long,
    @field:Schema(allowableValues = ["movie", "show"]) val kind: String,
    val tmdbId: Int,
    val imdbId: String?,
    @field:Schema(description = "Original title, or the localised one for non-Latin originals")
    val displayTitle: String,
    @field:Schema(description = "The other one of the two, null when they're the same")
    val subtitle: String?,
    val originalTitle: String,
    val year: Int?,
    val runtimeMin: Int?,
    val overview: String?,
    val posterPath: String?,
    val imdbRating: BigDecimal?,
)

/** Read side of the catalog for other modules. */
@Service
class CatalogTitles(
    private val dsl: DSLContext,
) {
    /** Summaries in [lang] (overview falls back to English); unknown ids are left out. */
    fun summaries(
        ids: Collection<Long>,
        lang: Lang,
    ): Map<Long, TitleSummary> {
        if (ids.isEmpty()) return emptyMap()
        val texts =
            dsl
                .selectFrom(TITLE_TEXT)
                .where(TITLE_TEXT.TITLE_ID.`in`(ids))
                .fetch()
                .groupBy { it.titleId!! }
        return dsl
            .selectFrom(TITLE)
            .where(TITLE.ID.`in`(ids))
            .fetch()
            .associate { t ->
                val byLang = texts[t.id].orEmpty().associateBy { Lang.of(it.lang!!) }
                val display = TitleDisplay.of(t.originalTitle!!, byLang.mapValues { it.value.title }, lang)
                t.id!! to
                    TitleSummary(
                        id = t.id!!,
                        kind = t.kind!!,
                        tmdbId = t.tmdbId!!,
                        imdbId = t.imdbId,
                        displayTitle = display.displayTitle,
                        subtitle = display.subtitle,
                        originalTitle = t.originalTitle!!,
                        year = t.year?.toInt(),
                        runtimeMin = t.runtimeMin,
                        overview = byLang[lang]?.overview ?: byLang[Lang.EN]?.overview,
                        posterPath = t.posterPath,
                        imdbRating = t.imdbRating,
                    )
            }
    }
}
