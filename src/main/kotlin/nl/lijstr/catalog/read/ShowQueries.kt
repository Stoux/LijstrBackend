package nl.lijstr.catalog.read

import nl.lijstr.catalog.Airing
import nl.lijstr.catalog.EpisodeAir
import nl.lijstr.catalog.EpisodeMeta
import nl.lijstr.catalog.EpisodeSkeleton
import nl.lijstr.catalog.NetworkRef
import nl.lijstr.catalog.Release
import nl.lijstr.catalog.SeasonMeta
import nl.lijstr.catalog.ShowEpisodes
import nl.lijstr.catalog.ShowMeta
import nl.lijstr.catalog.TitleKind
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_ENTRY
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_SEASON
import nl.lijstr.platform.jooq.Tables.NETWORK
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_NETWORK
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime

/** Shows read in their effective order: aired, or the picked episode group (`episode_order_entry`). */
@Component
class ShowQueries(
    private val dsl: DSLContext,
) {
    private val seasonNo = DSL.coalesce(EPISODE_ORDER_ENTRY.SEASON, SEASON.NUMBER).`as`("eff_season")
    private val episodeNo = DSL.coalesce(EPISODE_ORDER_ENTRY.NUMBER, EPISODE.NUMBER).`as`("eff_number")

    /** Aired order, or in the group: episodes the group leaves out drop out. */
    private val inOrder: Condition = TITLE.EPISODE_ORDER.eq(AIRED).or(EPISODE_ORDER_ENTRY.EPISODE_ID.isNotNull)

    fun showMeta(
        titleIds: Collection<Long>,
        today: LocalDate,
        now: OffsetDateTime,
    ): Map<Long, ShowMeta> {
        val shows =
            dsl
                .select(TITLE.ID, TITLE.STATUS, TITLE.ANTHOLOGY, TITLE.EPISODE_ORDER, TITLE.EPISODE_ORDER_NAME)
                .from(TITLE)
                .where(TITLE.ID.`in`(titleIds), TITLE.KIND.eq(TitleKind.SHOW.db))
                .fetch()
        if (shows.isEmpty()) return emptyMap()
        val ids = shows.map { it.value1()!! }
        val networks = networkIds(ids)
        val episodes = episodeAirs(ids)
        val seasonsTable = mainSeasonCounts(ids)
        return shows.associate { r ->
            val id = r.value1()!!
            val eps = episodes[id].orEmpty()
            val main = eps.filter { it.season > 0 }
            id to
                ShowMeta(
                    status = r.value2(),
                    networks = networks[id].orEmpty(),
                    anthology = r.value3() == true,
                    order = orderName(r.value4(), r.value5()),
                    // Before the episode sync only the season table knows.
                    seasons = if (main.isEmpty()) seasonsTable[id] ?: 0 else main.map { it.season }.distinct().size,
                    nextEpisode = main.filter { upcoming(it, today, now) }.minWithOrNull(AIR_ORDER),
                )
        }
    }

    fun networks(ids: Collection<Int>): Map<Int, NetworkRef> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .selectFrom(NETWORK)
                .where(NETWORK.ID.`in`(ids))
                .fetch()
                .associate { it.id!! to NetworkRef(it.id!!, it.name!!, it.logoPath) }
        }

    /** Seasons and episodes of one show; null for an unknown id or a movie. */
    fun episodes(titleId: Long): ShowEpisodes? {
        val show =
            dsl
                .select(TITLE.EPISODE_ORDER, TITLE.EPISODE_ORDER_NAME)
                .from(TITLE)
                .where(TITLE.ID.eq(titleId), TITLE.KIND.eq(TitleKind.SHOW.db))
                .fetchOne() ?: return null
        val episodes =
            effective(
                listOf(titleId),
                EPISODE.NAME,
                EPISODE.OVERVIEW,
                EPISODE.RUNTIME_MIN,
                EPISODE.STILL_PATH,
                EPISODE.IMDB_RATING,
                EPISODE.IMDB_VOTES,
                EPISODE.TMDB_RATING,
                EPISODE.TMDB_VOTES,
            ).map { r ->
                EpisodeMeta(
                    id = r[EPISODE.ID]!!,
                    season = r[seasonNo]!!.toInt(),
                    number = r[episodeNo]!!.toInt(),
                    name = r[EPISODE.NAME],
                    overview = r[EPISODE.OVERVIEW],
                    airDate = r[EPISODE.AIR_DATE],
                    airAt = r[EPISODE.AIR_INSTANT],
                    runtime = r[EPISODE.RUNTIME_MIN],
                    still = r[EPISODE.STILL_PATH],
                    imdb = r[EPISODE.IMDB_RATING],
                    imdbVotes = r[EPISODE.IMDB_VOTES],
                    tmdb = r[EPISODE.TMDB_RATING],
                    tmdbVotes = r[EPISODE.TMDB_VOTES],
                )
            }
        val aired = show.value1() == AIRED
        val seasons = if (aired) airedSeasons(titleId, episodes) else groupSeasons(titleId, episodes)
        return ShowEpisodes(orderName(show.value1(), show.value2()), seasons, episodes)
    }

    fun showsOf(episodeIds: Collection<Long>): Map<Long, Long> =
        if (episodeIds.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .select(EPISODE.ID, EPISODE.TITLE_ID)
                .from(EPISODE)
                .where(EPISODE.ID.`in`(episodeIds))
                .fetchMap({ it.value1()!! }, { it.value2()!! })
        }

    fun seasonIds(titleIds: Collection<Long>): Map<Long, Map<Int, Long>> =
        if (titleIds.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .select(SEASON.TITLE_ID, SEASON.NUMBER, SEASON.ID)
                .from(SEASON)
                .where(SEASON.TITLE_ID.`in`(titleIds))
                .fetch()
                .groupBy({ it.value1()!! }, { it.value2()!!.toInt() to it.value3()!! })
                .mapValues { it.value.toMap() }
        }

    fun skeletons(titleIds: Collection<Long>): Map<Long, List<EpisodeSkeleton>> =
        effective(titleIds).groupBy({ it[EPISODE.TITLE_ID]!! }) { r ->
            val s = r[seasonNo]!!.toInt()
            EpisodeSkeleton(r[EPISODE.ID]!!, s, r[episodeNo]!!.toInt(), r[EPISODE.AIR_DATE], s == 0)
        }

    fun airing(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Airing> =
        effective(titleIds, condition = EPISODE.AIR_DATE.between(from, to))
            .map { r ->
                val n = r[episodeNo]!!.toInt()
                Airing(
                    titleId = r[EPISODE.TITLE_ID]!!,
                    episodeId = r[EPISODE.ID]!!,
                    season = r[seasonNo]!!.toInt(),
                    number = n,
                    airDate = r[EPISODE.AIR_DATE]!!,
                    airAt = r[EPISODE.AIR_INSTANT],
                    premiere = n == 1,
                )
            }.sortedWith(compareBy({ it.airDate }, { it.airAt }, { it.titleId }, { it.season }, { it.number }))

    fun releases(
        from: LocalDate,
        to: LocalDate,
        titleIds: Collection<Long>,
    ): List<Release> =
        if (titleIds.isEmpty()) {
            emptyList()
        } else {
            dsl
                .select(TITLE.ID, TITLE.RELEASE_DATE)
                .from(TITLE)
                .where(TITLE.ID.`in`(titleIds), TITLE.KIND.eq(TitleKind.MOVIE.db), TITLE.RELEASE_DATE.between(from, to))
                .orderBy(TITLE.RELEASE_DATE, TITLE.ID)
                .fetch()
                .map { Release(it.value1()!!, it.value2()!!) }
        }

    /** Episodes of [titleIds] in effective order, with [extra] columns. */
    private fun effective(
        titleIds: Collection<Long>,
        vararg extra: org.jooq.Field<*>,
        condition: Condition = DSL.noCondition(),
    ): List<Record> {
        if (titleIds.isEmpty()) return emptyList()
        return dsl
            .select(EPISODE.ID, EPISODE.TITLE_ID, EPISODE.AIR_DATE, EPISODE.AIR_INSTANT, seasonNo, episodeNo, *extra)
            .from(EPISODE)
            .join(SEASON)
            .on(SEASON.ID.eq(EPISODE.SEASON_ID))
            .join(TITLE)
            .on(TITLE.ID.eq(EPISODE.TITLE_ID))
            .leftJoin(EPISODE_ORDER_ENTRY)
            .on(EPISODE_ORDER_ENTRY.EPISODE_ID.eq(EPISODE.ID))
            .where(EPISODE.TITLE_ID.`in`(titleIds), inOrder, condition)
            .orderBy(EPISODE.TITLE_ID, seasonNo, episodeNo)
            .fetch()
    }

    private fun episodeAirs(ids: Collection<Long>): Map<Long, List<EpisodeAir>> =
        effective(ids).groupBy({ it[EPISODE.TITLE_ID]!! }) { r ->
            EpisodeAir(
                r[EPISODE.ID]!!,
                r[seasonNo]!!.toInt(),
                r[episodeNo]!!.toInt(),
                r[EPISODE.AIR_DATE],
                r[EPISODE.AIR_INSTANT],
            )
        }

    private fun networkIds(ids: Collection<Long>): Map<Long, List<Int>> =
        dsl
            .select(TITLE_NETWORK.TITLE_ID, TITLE_NETWORK.NETWORK_ID)
            .from(TITLE_NETWORK)
            .where(TITLE_NETWORK.TITLE_ID.`in`(ids))
            .orderBy(TITLE_NETWORK.TITLE_ID, TITLE_NETWORK.ORD)
            .fetch()
            .groupBy({ it.value1()!! }) { it.value2()!! }

    private fun mainSeasonCounts(ids: Collection<Long>): Map<Long, Int> =
        dsl
            .select(SEASON.TITLE_ID, DSL.count())
            .from(SEASON)
            .where(SEASON.TITLE_ID.`in`(ids), SEASON.NUMBER.gt(0))
            .groupBy(SEASON.TITLE_ID)
            .fetch()
            .associate { it.value1()!! to it.value2() }

    private fun airedSeasons(
        titleId: Long,
        episodes: List<EpisodeMeta>,
    ): List<SeasonMeta> {
        val counts = episodes.groupingBy { it.season }.eachCount()
        return dsl
            .selectFrom(SEASON)
            .where(SEASON.TITLE_ID.eq(titleId))
            .orderBy(SEASON.NUMBER)
            .fetch()
            .map { s ->
                val n = s.number!!.toInt()
                SeasonMeta(n, s.name, s.airDate, s.posterPath, counts[n] ?: s.episodeCount?.toInt() ?: 0, s.tmdbRating)
            }
    }

    private fun groupSeasons(
        titleId: Long,
        episodes: List<EpisodeMeta>,
    ): List<SeasonMeta> {
        val names =
            dsl
                .select(EPISODE_ORDER_SEASON.SEASON, EPISODE_ORDER_SEASON.NAME)
                .from(EPISODE_ORDER_SEASON)
                .where(EPISODE_ORDER_SEASON.TITLE_ID.eq(titleId))
                .fetch()
                .associate { it.value1()!!.toInt() to it.value2() }
        return episodes.groupBy { it.season }.toSortedMap().map { (n, eps) ->
            SeasonMeta(n, names[n], eps.mapNotNull { it.airDate }.minOrNull(), null, eps.size)
        }
    }

    private fun upcoming(
        e: EpisodeAir,
        today: LocalDate,
        now: OffsetDateTime,
    ): Boolean = e.airAt?.isAfter(now) ?: (e.airDate != null && !e.airDate.isBefore(today))

    companion object {
        const val AIRED = "aired"

        fun orderName(
            order: String?,
            name: String?,
        ): String = if (order == null || order == AIRED) AIRED else name ?: order

        private val AIR_ORDER = compareBy<EpisodeAir>({ it.airDate }, { it.season }, { it.number })
    }
}
