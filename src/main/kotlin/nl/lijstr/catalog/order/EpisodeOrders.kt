package nl.lijstr.catalog.order

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.read.ShowQueries
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_ENTRY
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_SEASON
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.springframework.stereotype.Service

/** A TMDB episode group as the show page's picker shows it. */
data class EpisodeGroupRef(
    val id: String,
    val name: String,
    /** original_air_date, absolute, dvd, digital, story_arc, production, tv or other. */
    val type: String,
    val seasons: Int,
    val episodes: Int,
    val description: String?,
)

/** A show's order after a change: `aired`, or the group's name and id. */
data class EpisodeOrder(
    val order: String,
    val groupId: String?,
)

/**
 * The effective episode order of shows: aired, or a TMDB episode group. Watches stay on episode
 * ids, so switching order moves nobody's progress.
 */
@Service
class EpisodeOrders(
    private val dsl: DSLContext,
    private val tmdb: TmdbClient,
    private val sync: CatalogSync,
) {
    /** TMDB's groups for a show; empty while TMDB is off. */
    fun groups(titleId: Long): List<EpisodeGroupRef> {
        val tmdbId = showTmdbId(titleId)
        if (!tmdb.enabled) return emptyList()
        return tmdb.episodeGroups(tmdbId).map {
            EpisodeGroupRef(
                it.id,
                it.name,
                EpisodeGroupMapping.typeName(it.type),
                it.groupCount,
                it.episodeCount,
                it.description,
            )
        }
    }

    fun current(titleId: Long): EpisodeOrder {
        val r =
            dsl
                .select(TITLE.EPISODE_ORDER, TITLE.EPISODE_ORDER_NAME)
                .from(TITLE)
                .where(TITLE.ID.eq(titleId))
                .fetchOne() ?: throw ApiException(ErrorCode.NOT_FOUND)
        val group = r.value1()?.takeIf { it != ShowQueries.AIRED }
        return EpisodeOrder(ShowQueries.orderName(r.value1(), r.value2()), group)
    }

    /** Switches a show to [groupId], or back to aired with null. */
    fun apply(
        titleId: Long,
        groupId: String?,
    ): EpisodeOrder {
        val tmdbId = showTmdbId(titleId)
        if (groupId == null) {
            write(titleId, null, null, null)
        } else {
            if (!tmdb.enabled) {
                throw ApiException(
                    ErrorCode.SERVICE_UNAVAILABLE,
                    "TMDB_API_KEY is not set",
                    reason = CatalogSync.TMDB_OFF,
                )
            }
            val group =
                tmdb.episodeGroup(groupId)?.takeIf { g -> tmdb.episodeGroups(tmdbId).any { it.id == g.id } }
                    ?: throw ApiException(ErrorCode.NOT_FOUND, "Not an episode group of this show")
            ensureEpisodes(titleId, tmdbId, group.groups.flatMap { p -> p.episodes.map { it.seasonNumber } }.toSet())
            write(titleId, groupId, group.name, EpisodeGroupMapping.map(group, ourEpisodes(titleId)))
        }
        sync.announce(setOf(titleId))
        return current(titleId)
    }

    /** After an episode sync: new episodes get their place in the picked group. */
    fun refresh(titleId: Long) {
        val groupId = current(titleId).groupId ?: return
        val group = tmdb.takeIf { it.enabled }?.episodeGroup(groupId) ?: return
        write(titleId, groupId, group.name, EpisodeGroupMapping.map(group, ourEpisodes(titleId)))
    }

    private fun ensureEpisodes(
        titleId: Long,
        tmdbId: Long,
        seasons: Set<Int>,
    ) {
        val have =
            dsl
                .selectDistinct(SEASON.NUMBER)
                .from(EPISODE)
                .join(SEASON)
                .on(SEASON.ID.eq(EPISODE.SEASON_ID))
                .where(EPISODE.TITLE_ID.eq(titleId))
                .fetch(SEASON.NUMBER)
                .mapNotNull { it?.toInt() }
                .toSet()
        val missing = seasons - have
        if (missing.isNotEmpty()) sync.syncEpisodes(titleId, tmdbId, missing.sorted())
    }

    private fun ourEpisodes(titleId: Long): Map<Pair<Int, Int>, Long> =
        dsl
            .select(SEASON.NUMBER, EPISODE.NUMBER, EPISODE.ID)
            .from(EPISODE)
            .join(SEASON)
            .on(SEASON.ID.eq(EPISODE.SEASON_ID))
            .where(EPISODE.TITLE_ID.eq(titleId))
            .fetch()
            .associate { (it.value1()!!.toInt() to it.value2()!!.toInt()) to it.value3()!! }

    private fun write(
        titleId: Long,
        groupId: String?,
        name: String?,
        order: GroupOrder?,
    ) {
        dsl.transaction { tx ->
            val db = tx.dsl()
            db.deleteFrom(EPISODE_ORDER_ENTRY).where(EPISODE_ORDER_ENTRY.TITLE_ID.eq(titleId)).execute()
            db.deleteFrom(EPISODE_ORDER_SEASON).where(EPISODE_ORDER_SEASON.TITLE_ID.eq(titleId)).execute()
            db
                .update(TITLE)
                .set(TITLE.EPISODE_ORDER, groupId ?: ShowQueries.AIRED)
                .set(TITLE.EPISODE_ORDER_NAME, name)
                .where(TITLE.ID.eq(titleId))
                .execute()
            if (order == null) return@transaction
            order.entries.chunked(BATCH).forEach { chunk ->
                chunk
                    .fold(
                        db.insertInto(
                            EPISODE_ORDER_ENTRY,
                            EPISODE_ORDER_ENTRY.EPISODE_ID,
                            EPISODE_ORDER_ENTRY.TITLE_ID,
                            EPISODE_ORDER_ENTRY.SEASON,
                            EPISODE_ORDER_ENTRY.NUMBER,
                        ),
                    ) { q, e -> q.values(e.episodeId, titleId, e.season.toShort(), e.number.toShort()) }
                    .execute()
            }
            if (order.seasonNames.isNotEmpty()) {
                order.seasonNames.entries
                    .fold(
                        db.insertInto(
                            EPISODE_ORDER_SEASON,
                            EPISODE_ORDER_SEASON.TITLE_ID,
                            EPISODE_ORDER_SEASON.SEASON,
                            EPISODE_ORDER_SEASON.NAME,
                        ),
                    ) {
                        q,
                        (n, label),
                        ->
                        q.values(titleId, n.toShort(), label)
                    }.execute()
            }
        }
    }

    private fun showTmdbId(titleId: Long): Long =
        dsl
            .select(TITLE.TMDB_ID)
            .from(TITLE)
            .where(TITLE.ID.eq(titleId), TITLE.KIND.eq(TitleKind.SHOW.db))
            .fetchOne(TITLE.TMDB_ID)
            ?.toLong() ?: throw ApiException(ErrorCode.NOT_FOUND)

    private companion object {
        const val BATCH = 500
    }
}
