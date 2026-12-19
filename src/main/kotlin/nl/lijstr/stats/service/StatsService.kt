package nl.lijstr.stats.service

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.integrations.PlaybackLogged
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.opinions.calculation.TasteMatch
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.stats.calculation.GroupFacts
import nl.lijstr.stats.calculation.GroupStats
import nl.lijstr.stats.calculation.GroupStatsCalc
import nl.lijstr.stats.calculation.Others
import nl.lijstr.stats.calculation.Period
import nl.lijstr.stats.calculation.PersonFacts
import nl.lijstr.stats.calculation.PersonalStats
import nl.lijstr.stats.calculation.PersonalStatsCalc
import nl.lijstr.stats.calculation.StatsType
import nl.lijstr.stats.calculation.UserScore
import nl.lijstr.stats.read.ConnectionName
import nl.lijstr.stats.read.FactsLoader
import nl.lijstr.stats.read.StatsReads
import nl.lijstr.stats.read.TitleCard
import nl.lijstr.stats.read.TitleInfo
import nl.lijstr.stats.read.UserData
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

data class PersonalStatsResponse(
    val stats: PersonalStats,
    val titles: Map<Long, TitleCard>,
    val users: Map<Long, UserRef>,
    val connections: Map<Long, ConnectionName>,
)

data class GroupStatsResponse(
    val groupId: Long,
    val stats: GroupStats,
    val titles: Map<Long, TitleCard>,
    val users: Map<Long, UserRef>,
)

/** A group as stats reads it: who counts and what's on its list. */
data class StatsGroup(
    val id: Long,
    val movieOwners: Set<Long>,
    val showOwners: Set<Long>,
    val listed: Set<Long>,
) {
    val members: List<Long> get() = (movieOwners + showOwners).sorted()
}

/**
 * Stats from live SQL with a per-person cache (calculations.md §10), evicted when someone's
 * opinions or watches change; a short TTL covers writes that send no event.
 */
@Service
class StatsService(
    private val loader: FactsLoader,
    private val reads: StatsReads,
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
    private val clock: Clock,
) {
    private val people: Cache<Long, UserData> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(TTL)
            .maximumSize(CACHED)
            .build()
    private val info: Cache<Set<Long>, TitleInfo> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(
                TTL,
            ).maximumSize(CACHED_INFO)
            .build()

    fun today(): LocalDate = LocalDate.now(clock.withZone(StatsReads.AMSTERDAM))

    fun personal(
        userId: Long,
        period: Period,
        type: StatsType,
    ): PersonalStatsResponse {
        val me = data(listOf(userId)).getValue(userId)
        val titles = titles(me)
        val facts = personFacts(userId, me, titles)
        val stats = PersonalStatsCalc.compute(facts, period, type, today())
        val connections = reads.connections(stats.where.mapNotNull { it.connectionId })
        val refs =
            users
                .refs(
                    stats.compare.map { it.userId } + connections.values.map { it.ownerId },
                ).associateBy { it.id }
        val shown =
            stats.vsImdb.map { it.titleId } +
                listOfNotNull(
                    stats.records.rewatched?.titleId,
                    stats.records.strictest?.titleId,
                    stats.records.binge?.titleId,
                )
        return PersonalStatsResponse(stats, loader.titles(shown).cards, refs, connections)
    }

    /** Members count everyone who shares; in a public group, outsiders only see public profiles counted. */
    fun group(
        viewer: Long?,
        slug: String,
        period: Period,
        type: StatsType,
    ): GroupStatsResponse {
        val viewed = visibility.visibleGroup(viewer, slug) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val group = statsGroup(viewed.ref.id, viewed.member)
        val all = data(group.members)
        val facts = groupFacts(group, all)
        val stats = GroupStatsCalc.compute(facts, period, type, today())
        val ids =
            stats.divisive.map { it.titleId } + stats.consensus.map { it.titleId } + stats.vsImdb.map { it.titleId }
        val cards = loader.titles(ids).cards
        return GroupStatsResponse(group.id, stats, cards, users.refs(group.members).associateBy { it.id })
    }

    /** The group behind [slug] for a member; 404 for anyone else. */
    fun statsGroup(
        viewer: Long,
        slug: String,
    ): StatsGroup {
        val viewed =
            visibility.visibleGroup(viewer, slug)?.takeIf { it.member } ?: throw ApiException(ErrorCode.NOT_FOUND)
        return statsGroup(viewed.ref.id)
    }

    fun statsGroup(
        groupId: Long,
        member: Boolean = true,
    ): StatsGroup =
        StatsGroup(
            groupId,
            visibility.sharedOwners(ContentKind.MOVIES, groupId, member),
            visibility.sharedOwners(ContentKind.SHOWS, groupId, member),
            groupLists.titles(groupId).map { it.titleId }.toSet(),
        )

    /** Film scores count from those who share films in the group, show scores from those who share shows. */
    fun groupFacts(
        group: StatsGroup,
        all: Map<Long, UserData>,
    ): GroupFacts {
        val films = group.movieOwners.associateWith { u -> all[u]?.scores.orEmpty().filter { !it.show } }
        val imdb = lean(group.listed).facts.mapNotNull { (id, f) -> f.imdb?.let { id to it } }.toMap()
        return GroupFacts(
            memberIds = group.members,
            scores =
                group.members.flatMap { u ->
                    all[u]?.scores.orEmpty().filter {
                        (it.show && u in group.showOwners) ||
                            (!it.show && u in group.movieOwners)
                    }
                },
            watches = group.members.flatMap { u -> all[u]?.watches.orEmpty() },
            listed = group.listed,
            imdb = imdb,
            match = { a, b -> TasteMatch.of(scoreMap(films[a]), scoreMap(films[b])).pct },
        )
    }

    /** The person's facts with taste matches against everyone who shares films with them. */
    fun personFacts(
        userId: Long,
        me: UserData,
        titles: TitleInfo,
    ): PersonFacts {
        val sharers = filmSharers(userId)
        val theirs = data(sharers)
        val mine = scoreMap(me.scores.filter { !it.show })
        val matches =
            sharers.associateWith { u ->
                TasteMatch.of(mine, scoreMap(theirs[u]?.scores.orEmpty().filter { !it.show })).let { it.pct to it.n }
            }
        return PersonFacts(me.watches, me.scores, me.shows, titles.facts, titles.genreNames, matches)
    }

    /** Others' film scores the viewer may compare with: shared members, titles on a shared list. */
    fun others(userId: Long): Others {
        val perTitle = mutableMapOf<Long, MutableSet<Long>>()
        groups.groupsOf(userId).forEach { g ->
            val owners = visibility.sharedOwners(ContentKind.MOVIES, g.id, true) - userId
            groupLists.titles(g.id).forEach { t -> perTitle.getOrPut(t.titleId) { mutableSetOf() } += owners }
        }
        val data = data(perTitle.values.flatten().toSet())
        val scores =
            perTitle.mapValues { (title, owners) ->
                owners.mapNotNull { u ->
                    data[u]?.scores?.firstOrNull { !it.show && it.titleId == title }?.let { UserScore(u, it.score) }
                }
            }
        return Others(scores.filterValues { it.isNotEmpty() })
    }

    fun data(userIds: Collection<Long>): Map<Long, UserData> {
        val missing = userIds.filter { people.getIfPresent(it) == null }
        if (missing.isNotEmpty()) loader.load(missing, today()).forEach { (u, d) -> people.put(u, d) }
        return userIds.associateWith { people.getIfPresent(it) ?: loader.load(listOf(it), today()).getValue(it) }
    }

    /** Genres, IMDb and year of everything the person watched or scored; no cards. */
    fun titles(data: UserData): TitleInfo =
        lean((data.watches.map { it.titleId } + data.scores.map { it.titleId }).toSet())

    private fun lean(ids: Set<Long>): TitleInfo =
        info.get(ids) {
            TitleInfo(reads.titleFacts(it), emptyMap(), reads.genreNames())
        }

    @EventListener
    fun on(event: OpinionChanged) = people.invalidate(event.userId)

    @EventListener
    fun on(event: PlaybackLogged) = people.invalidate(event.userId)

    private fun filmSharers(userId: Long): Set<Long> =
        groups.groupsOf(userId).flatMap { visibility.sharedOwners(ContentKind.MOVIES, it.id, true) }.toSet() - userId

    private fun scoreMap(scores: List<nl.lijstr.stats.calculation.ScoreFact>?): Map<Long, Double> =
        scores.orEmpty().associate { it.titleId to it.score }

    private companion object {
        val TTL: Duration = Duration.ofMinutes(10)
        const val CACHED = 500L
        const val CACHED_INFO = 50L
    }
}
