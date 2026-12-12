package nl.lijstr.opinions.taste

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.opinions.calculation.Expected
import nl.lijstr.opinions.calculation.Habits
import nl.lijstr.opinions.calculation.Match
import nl.lijstr.opinions.calculation.OtherScore
import nl.lijstr.opinions.calculation.TasteMatch
import nl.lijstr.platform.jooq.Tables.RATING
import org.jooq.DSLContext
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * Taste match and Verwacht (calculations.md §3-4), computed on demand: at ~12 people with ~900
 * scores each that's milliseconds, so no nightly table (yet). Others' scores only count on titles
 * on a group list you share, so nothing off-list leaks through a prediction.
 */
@Service
class Taste(
    private val db: DSLContext,
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val visibility: VisibilityService,
    private val catalog: Catalog,
) {
    private val scoreCache: Cache<Long, Map<Long, Double>> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(
                TTL,
            ).maximumSize(CACHED)
            .build()

    fun matches(viewer: Long): Map<Long, Match> {
        val mine = scores(viewer)
        return groups.coMemberIds(viewer).associateWith { TasteMatch.of(mine, scores(it)) }
    }

    /** Verwacht per title for [viewer]; null when there's nothing to go on. */
    fun expected(
        viewer: Long,
        titleIds: Collection<Long>,
    ): Map<Long, Double?> {
        if (titleIds.isEmpty()) return emptyMap()
        val mine = scores(viewer)
        val imdbAll =
            catalog
                .listMeta(mine.keys + titleIds, Lang.EN)
                .titles
                .mapNotNull { (id, meta) -> meta.imdb?.let { id to it.toDouble() } }
                .toMap()
        val habits =
            Habits(
                mean = if (mine.isEmpty()) 0.0 else mine.values.average(),
                imdbOffset =
                    mine
                        .mapNotNull { (t, s) ->
                            imdbAll[t]?.let { s - it }
                        }.takeIf { it.isNotEmpty() }
                        ?.average(),
            )
        // Without scores of your own there's no scale to put the group on: IMDb alone.
        val sharers = if (mine.isEmpty()) emptyMap() else sharersPerTitle(viewer, titleIds)
        val matches = matches(viewer)
        return titleIds.associateWith { title ->
            val others =
                sharers[title].orEmpty().mapNotNull { other ->
                    val theirs = scores(other)
                    theirs[title]?.let { OtherScore(it, theirs.values.average(), matches[other]?.pct) }
                }
            Expected.of(habits, others, imdbAll[title])
        }
    }

    @EventListener
    fun on(event: OpinionChanged) = scoreCache.invalidate(event.userId)

    /** Latest film scores (no shows), for Vergelijk and the profile's "% eens met jou". */
    fun filmScores(userId: Long): Map<Long, Double> {
        val all = scores(userId)
        val films =
            catalog
                .listMeta(all.keys, Lang.EN)
                .titles
                .filterValues { it.kind == TitleKind.MOVIE }
                .keys
        return all.filterKeys { it in films }
    }

    /** Latest title-level scores. */
    fun scores(userId: Long): Map<Long, Double> =
        scoreCache.get(userId) {
            db
                .select(RATING.TITLE_ID, RATING.SCORE)
                .from(RATING)
                .where(RATING.USER_ID.eq(it), RATING.LATEST.isTrue, RATING.SEASON_ID.isNull, RATING.SCORE.isNotNull)
                .fetchMap({ r -> r.value1() }, { r -> r.value2().toDouble() })
        }

    /** Per title: the people whose score may count, from the viewer's groups that list it. */
    private fun sharersPerTitle(
        viewer: Long,
        titleIds: Collection<Long>,
    ): Map<Long, Set<Long>> {
        val owners =
            groups.groupsOf(viewer).associate {
                it.id to
                    (visibility.sharedOwners(ContentKind.MOVIES, it.id, true) - viewer)
            }
        if (owners.isEmpty()) return emptyMap()
        val listed = groupLists.listing(titleIds, owners.keys)
        return listed.mapValues { (_, groupIds) -> groupIds.flatMap { owners[it].orEmpty() }.toSet() }
    }

    private companion object {
        val TTL: Duration = Duration.ofMinutes(10)
        const val CACHED = 1_000L
    }
}
