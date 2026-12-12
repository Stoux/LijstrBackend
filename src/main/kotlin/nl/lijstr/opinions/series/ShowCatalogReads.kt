package nl.lijstr.opinions.series

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.EpisodeMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.watching.calculation.EpisodeRef
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Optional
import kotlin.jvm.optionals.getOrNull

data class ShowInfo(
    /** returning, ended or canceled; null when TMDB didn't say. */
    val status: String?,
    val running: Boolean,
    val anthology: Boolean,
    /** `aired` or a TMDB episode group name. */
    val order: String,
)

data class SeasonRow(
    /** The stored season with this number (season ratings and states hang on it); null when a group order has more. */
    val id: Long?,
    val number: Int,
    val name: String?,
    val airDate: LocalDate?,
    val episodeCount: Int?,
    val poster: String?,
)

data class EpisodeRow(
    val id: Long,
    val titleId: Long,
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
 * Seasons and episodes for series in each show's effective order, from the catalog's
 * [ShowCatalog]. The two id lookups its API doesn't offer yet (an episode's show, season ids by
 * number) are read here directly.
 */
@Component
class ShowCatalogReads(
    private val db: DSLContext,
    private val catalog: Catalog,
    private val shows: ShowCatalog,
) {
    // Every series read needs these, several times per request; they only change on a catalog
    // sync or order change, which announce the titles. Films are cached as "not a show" too.
    private val infos: Cache<Long, Optional<ShowInfo>> = Caffeine.newBuilder().maximumSize(CACHED).build()
    private val skeletonCache: Cache<Long, List<EpisodeRef>> = Caffeine.newBuilder().maximumSize(CACHED).build()
    private val backdrops: Cache<Long, Optional<String>> = Caffeine.newBuilder().maximumSize(CACHED).build()

    @EventListener
    fun on(event: TitlesRefreshed) {
        infos.invalidateAll(event.titleIds)
        skeletonCache.invalidateAll(event.titleIds)
        backdrops.invalidateAll(event.titleIds)
    }

    /** Shows only: other ids are left out. */
    fun info(titleIds: Collection<Long>): Map<Long, ShowInfo> =
        infos
            .getAll(titleIds.toSet()) { missing ->
                val metas = catalog.listMeta(missing, Lang.EN).titles
                missing.associateWith { id ->
                    Optional.ofNullable(
                        metas[id]?.show?.let {
                            ShowInfo(it.status, it.status != "ended" && it.status != "canceled", it.anthology, it.order)
                        },
                    )
                }
            }.mapNotNull { (id, info) -> info.getOrNull()?.let { id to it } }
            .toMap()

    /** Every show's episodes in effective order, without text: what progress needs. Films are left out. */
    fun skeletons(titleIds: Collection<Long>): Map<Long, List<EpisodeRef>> =
        skeletonCache
            .getAll(titleIds.toSet()) { missing ->
                val found = shows.episodeSkeletons(missing)
                missing.associateWith { id -> found[id].orEmpty().map { EpisodeRef(it.id, it.s, it.e, it.airDate) } }
            }.filterValues { it.isNotEmpty() }

    /** The title's backdrop (title page meta only), for the few cards that show one. */
    fun backdrop(
        titleId: Long,
        lang: Lang,
    ): String? = backdrops.get(titleId) { Optional.ofNullable(catalog.detail(it, lang)?.backdrop) }.getOrNull()

    /** Season id to (title, season number); effective season n is the stored season numbered n. */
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

    fun seasons(
        titleId: Long,
        lang: Lang = Lang.NL,
    ): List<SeasonRow> {
        val ids = seasonNumbers(listOf(titleId)).entries.associate { (id, key) -> key.second to id }
        return shows.episodes(titleId, lang)?.seasons.orEmpty().map {
            SeasonRow(ids[it.number], it.number, it.name, it.airDate, it.episodes, it.poster)
        }
    }

    fun episodes(
        titleId: Long,
        lang: Lang = Lang.NL,
    ): List<EpisodeRow> =
        shows
            .episodes(titleId, lang)
            ?.episodes
            .orEmpty()
            .map { it.row(titleId) }

    /** Null for unknown ids and for episodes the show's episode group leaves out. */
    fun episode(id: Long): EpisodeRow? {
        val titleId =
            db
                .select(EPISODE.TITLE_ID)
                .from(EPISODE)
                .where(EPISODE.ID.eq(id))
                .fetchOne(EPISODE.TITLE_ID) ?: return null
        return episodes(titleId).firstOrNull { it.id == id }
    }

    private fun EpisodeMeta.row(titleId: Long) =
        EpisodeRow(
            id,
            titleId,
            season,
            number,
            name,
            overview,
            airDate,
            airAt,
            runtime,
            still,
            imdb?.toDouble(),
            imdbVotes,
        )

    private companion object {
        const val CACHED = 20_000L
    }
}
