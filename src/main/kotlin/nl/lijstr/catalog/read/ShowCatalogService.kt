package nl.lijstr.catalog.read

import nl.lijstr.catalog.Airing
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.EpisodeSkeleton
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.Release
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.catalog.ShowEpisodes
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import java.time.LocalDate

@Service
class ShowCatalogService(
    private val dsl: DSLContext,
    private val shows: ShowQueries,
    private val meta: TitleMetaQueries,
    private val sync: CatalogSync,
) : ShowCatalog {
    override fun episodes(
        titleId: Long,
        lang: Lang,
    ): ShowEpisodes? {
        if (neverSynced(titleId) && sync.enabled) {
            val tmdbId = meta.showTmdbId(titleId)
            if (tmdbId != null) {
                sync.syncEpisodes(titleId, tmdbId, meta.seasonNumbers(titleId))
                sync.announce(setOf(titleId))
            }
        }
        return shows.episodes(titleId)
    }

    override fun episodeSkeletons(titleIds: Collection<Long>): Map<Long, List<EpisodeSkeleton>> =
        shows.skeletons(titleIds)

    override fun showsOf(episodeIds: Collection<Long>): Map<Long, Long> = shows.showsOf(episodeIds)

    override fun seasonIds(titleIds: Collection<Long>): Map<Long, Map<Int, Long>> = shows.seasonIds(titleIds)

    override fun airing(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Airing> = shows.airing(from, to, titleIds)

    override fun releases(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Release> = shows.releases(from, to, titleIds)

    /** Only the cheap pass so far: seasons, no episodes. */
    private fun neverSynced(titleId: Long): Boolean =
        dsl.fetchExists(TITLE, TITLE.ID.eq(titleId), TITLE.EPISODES_SYNCED_AT.isNull)
}
