package nl.lijstr.opinions.series

import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.watching.calculation.EpisodeRef
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime

data class ShowInfo(
    /** returning, ended or canceled; null when TMDB didn't say. */
    val status: String?,
    val running: Boolean,
    val anthology: Boolean,
    /** `aired` or a TMDB episode group name. */
    val order: String,
)

data class SeasonRow(
    val id: Long,
    val number: Int,
    val name: String?,
    val airDate: LocalDate?,
    val episodeCount: Int?,
    val poster: String?,
)

data class EpisodeRow(
    val id: Long,
    val titleId: Long,
    val seasonId: Long,
    val season: Int,
    val number: Int,
    val name: String?,
    val overview: String?,
    val airDate: LocalDate?,
    val airAt: OffsetDateTime?,
    val runtime: Int?,
    val still: String?,
    val imdb: Double?,
    val votes: Int?,
) {
    fun ref() = EpisodeRef(id, season, number, airDate)
}

/**
 * Read-only season and episode lookups, aired order only. Stand-in until the catalog offers
 * episodes in effective order (asked of Data); every catalog read for series lives here.
 */
@Component
class ShowCatalogReads(
    private val db: DSLContext,
) {
    fun info(titleIds: Collection<Long>): Map<Long, ShowInfo> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(TITLE.ID, TITLE.STATUS, TITLE.ANTHOLOGY, TITLE.EPISODE_ORDER)
                .from(TITLE)
                .where(TITLE.ID.eq(DSL.any(*titleIds.toTypedArray())))
                .fetchMap(
                    { it.value1() },
                    {
                        ShowInfo(
                            it.value2(),
                            it.value2() != "ended" && it.value2() != "canceled",
                            it.value3(),
                            it.value4(),
                        )
                    },
                )
        }

    /** Every show's episodes in order, without text: what progress needs. */
    fun skeletons(titleIds: Collection<Long>): Map<Long, List<EpisodeRef>> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(EPISODE.TITLE_ID, EPISODE.ID, SEASON.NUMBER, EPISODE.NUMBER, EPISODE.AIR_DATE)
                .from(EPISODE)
                .join(SEASON)
                .on(SEASON.ID.eq(EPISODE.SEASON_ID))
                .where(EPISODE.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())))
                .orderBy(EPISODE.TITLE_ID, SEASON.NUMBER, EPISODE.NUMBER)
                .fetchGroups(
                    { it.value1() },
                    { EpisodeRef(it.value2(), it.value3().toInt(), it.value4().toInt(), it.value5()) },
                )
        }

    /** Season id to (title, season number). */
    fun seasonNumbers(titleIds: Collection<Long>): Map<Long, Pair<Long, Int>> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(SEASON.ID, SEASON.TITLE_ID, SEASON.NUMBER)
                .from(SEASON)
                .where(SEASON.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())))
                .fetchMap({ it.value1() }, { it.value2() to it.value3().toInt() })
        }

    fun seasons(titleId: Long): List<SeasonRow> =
        db
            .selectFrom(SEASON)
            .where(SEASON.TITLE_ID.eq(titleId))
            .orderBy(SEASON.NUMBER)
            .fetch { SeasonRow(it.id, it.number.toInt(), it.name, it.airDate, it.episodeCount?.toInt(), it.posterPath) }

    fun episodes(titleId: Long): List<EpisodeRow> = select(EPISODE.TITLE_ID.eq(titleId))

    fun episode(id: Long): EpisodeRow? = select(EPISODE.ID.eq(id)).firstOrNull()

    fun episodesIn(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<EpisodeRow> =
        if (titleIds.isEmpty()) {
            emptyList()
        } else {
            select(EPISODE.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())).and(EPISODE.AIR_DATE.between(from, to)))
        }

    private fun select(condition: org.jooq.Condition): List<EpisodeRow> =
        db
            .select(EPISODE.asterisk(), SEASON.NUMBER)
            .from(EPISODE)
            .join(SEASON)
            .on(SEASON.ID.eq(EPISODE.SEASON_ID))
            .where(condition)
            .orderBy(EPISODE.TITLE_ID, SEASON.NUMBER, EPISODE.NUMBER)
            .fetch {
                val e = it.into(EPISODE)
                EpisodeRow(
                    e.id,
                    e.titleId,
                    e.seasonId,
                    it.get(SEASON.NUMBER).toInt(),
                    e.number.toInt(),
                    e.name,
                    e.overview,
                    e.airDate,
                    e.airInstant,
                    e.runtimeMin,
                    e.stillPath,
                    e.imdbRating?.toDouble(),
                    e.imdbVotes,
                )
            }
}
