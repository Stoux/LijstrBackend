package nl.lijstr.catalog.read

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.ExternalTimelineRow
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ListMeta
import nl.lijstr.catalog.PersonCredits
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleDetailMeta
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TmdbCard
import org.springframework.stereotype.Service

@Service
class CatalogService(
    private val meta: TitleMetaQueries,
    private val discovery: Discovery,
    private val sync: CatalogSync,
) : Catalog {
    override fun listMeta(
        ids: Collection<Long>,
        lang: Lang,
    ): ListMeta = meta.listMeta(ids, lang)

    override fun detail(
        id: Long,
        lang: Lang,
    ): TitleDetailMeta? = meta.detail(id, lang)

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

    override fun person(
        tmdbPersonId: Long,
        lang: Lang,
    ): PersonCredits? = discovery.person(tmdbPersonId, lang)

    override fun timeline(titleId: Long): List<ExternalTimelineRow> = meta.timeline(titleId)
}
