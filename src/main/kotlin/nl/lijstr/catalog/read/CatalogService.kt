package nl.lijstr.catalog.read

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.EpisodeRef
import nl.lijstr.catalog.ExternalTimelineRow
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ListMeta
import nl.lijstr.catalog.PersonCredits
import nl.lijstr.catalog.ProviderArrival
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleDetailMeta
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TmdbCard
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

@Service
class CatalogService(
    private val meta: TitleMetaQueries,
    private val discovery: Discovery,
    private val sync: CatalogSync,
    private val shows: ShowQueries,
    private val clock: Clock,
) : Catalog {
    override fun listMeta(
        ids: Collection<Long>,
        lang: Lang,
    ): ListMeta {
        val base = meta.listMeta(ids, lang)
        val showMeta = showMeta(base.titles.values)
        if (showMeta.isEmpty()) return base
        return base.copy(
            titles = base.titles.mapValues { (id, film) -> showMeta[id]?.let { film.copy(show = it) } ?: film },
            networks = shows.networks(showMeta.values.flatMap { it.networks }.toSet()),
        )
    }

    override fun detail(
        id: Long,
        lang: Lang,
    ): TitleDetailMeta? = meta.detail(id, lang)?.let(::withShow)

    private fun withShow(base: TitleDetailMeta): TitleDetailMeta {
        val show = showMeta(listOf(base.card))[base.card.id] ?: return base
        val names = shows.networks(show.networks)
        return base.copy(card = base.card.copy(show = show), networks = show.networks.mapNotNull(names::get))
    }

    private fun showMeta(titles: Collection<FilmMeta>) =
        shows.showMeta(
            titles.filter { it.kind == TitleKind.SHOW }.map { it.id },
            LocalDate.now(clock.withZone(AMSTERDAM)),
            OffsetDateTime.now(clock),
        )

    override fun search(
        query: String,
        lang: Lang,
        kind: TitleKind?,
        limit: Int,
    ): List<FilmMeta> {
        val ids = discovery.searchLocal(query, kind, limit)
        val titles = meta.listMeta(ids, lang).titles
        return ids.mapNotNull { titles[it] }
    }

    override fun searchTmdb(
        query: String,
        lang: Lang,
        kind: TitleKind?,
    ): List<TmdbCard> = discovery.searchTmdb(query, lang, kind)

    override fun shelf(
        shelf: Shelf,
        kind: TitleKind,
        lang: Lang,
    ): List<TmdbCard> = discovery.shelf(shelf, kind, lang)

    override fun ensureTitle(
        kind: TitleKind,
        tmdbId: Long,
    ): Long = sync.ensureTitle(kind, tmdbId)

    override fun ensureTitle(
        kind: TitleKind,
        tmdbId: Long?,
        imdbId: String?,
    ): Long? =
        meta.findLocal(kind, tmdbId, imdbId)
            ?: sync
                .takeIf { it.enabled }
                ?.let { (tmdbId ?: imdbId?.let { id -> it.findByImdb(kind, id) }) }
                ?.let { sync.findOrPull(kind, it) }

    override fun episode(
        titleId: Long,
        season: Int,
        number: Int,
    ): Long? =
        meta.episode(titleId, season, number) ?: meta.showTmdbId(titleId)?.takeIf { sync.enabled }?.let { tmdbId ->
            // A season we don't have yet (new on the server before our nightly sync).
            sync.syncEpisodes(titleId, tmdbId, (meta.seasonNumbers(titleId) + season).distinct())
            sync.announce(setOf(titleId))
            meta.episode(titleId, season, number)
        }

    override fun person(
        tmdbPersonId: Long,
        lang: Lang,
    ): PersonCredits? = discovery.person(tmdbPersonId, lang)

    override fun timeline(titleId: Long): List<ExternalTimelineRow> = meta.timeline(titleId)

    override fun episodeRefs(ids: Collection<Long>): Map<Long, EpisodeRef> = meta.episodeRefs(ids)

    override fun providerArrivals(
        ids: Collection<Long>,
        since: OffsetDateTime,
    ): Map<Long, ProviderArrival> = meta.providerArrivals(ids, since)

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
