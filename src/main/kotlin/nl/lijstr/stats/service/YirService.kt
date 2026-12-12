package nl.lijstr.stats.service

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.stats.YirSnapshotReady
import nl.lijstr.stats.calculation.GroupYearCalc
import nl.lijstr.stats.calculation.YearReviewCalc
import nl.lijstr.stats.calculation.YirGroup
import nl.lijstr.stats.calculation.YirMe
import nl.lijstr.stats.read.FactsLoader
import nl.lijstr.stats.read.StatsReads
import nl.lijstr.stats.read.TitleCard
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.Month

@Schema(enumAsRef = true)
enum class YirState(
    @get:JsonValue val code: String,
) {
    /** Before 1 December: a "so far" teaser. */
    LOCKED("locked"),

    /** December: computed on read. */
    LIVE("live"),

    /** Past years: the snapshot, never changes again. */
    FROZEN("frozen"),
}

data class YirYear(
    val year: Int,
    val state: YirState,
)

data class SoFar(
    val films: Int,
    val episodes: Int,
    val minutes: Int,
)

data class YirGroupView(
    val id: Long,
    val name: String,
    val cards: YirGroup,
)

data class YirResponse(
    val year: Int,
    val state: YirState,
    val oldLijstr: Boolean,
    val soFar: SoFar?,
    val me: YirMe?,
    val group: YirGroupView?,
    val titles: Map<Long, TitleCard>,
    val users: Map<Long, UserRef>,
)

/** Year in Review (calculations.md §11): opens 1 Dec, live through December, frozen from 1 Jan. */
@Service
class YirService(
    private val stats: StatsService,
    private val loader: FactsLoader,
    private val reads: StatsReads,
    private val snapshots: YirSnapshots,
    private val users: UserDirectory,
    private val groups: nl.lijstr.identity.UserGroupsLookup,
    private val events: ApplicationEventPublisher,
) {
    fun state(
        year: Int,
        today: LocalDate,
    ): YirState? =
        when {
            year > today.year -> null
            year < today.year -> YirState.FROZEN
            today.month == Month.DECEMBER -> YirState.LIVE
            else -> YirState.LOCKED
        }

    /** Years with something in them, newest first; this year always shows (locked or live). */
    fun years(userId: Long): List<YirYear> {
        val today = stats.today()
        val data = stats.data(listOf(userId)).getValue(userId)
        val years = data.watches.mapNotNull { it.date?.year } + data.scores.map { it.date.year } + today.year
        return years
            .filter { it <= today.year }
            .distinct()
            .sortedDescending()
            .map { YirYear(it, state(it, today)!!) }
    }

    fun review(
        userId: Long,
        year: Int,
        groupSlug: String?,
    ): YirResponse {
        val today = stats.today()
        val state = state(year, today) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val data = stats.data(listOf(userId)).getValue(userId)
        val old = YearReviewCalc.oldLijstr(year, data.watches)
        if (state == YirState.LOCKED) {
            val inYear = data.watches.filter { it.date?.year == year }
            val soFar =
                SoFar(
                    inYear
                        .filter { !it.show }
                        .map { it.titleId }
                        .toSet()
                        .size,
                    inYear.count {
                        it.episodeId !=
                            null
                    },
                    inYear.sumOf { it.minutes },
                )
            return YirResponse(year, state, old, soFar, null, null, emptyMap(), emptyMap())
        }
        val me = mine(userId, year, state)
        val group =
            groupSlug?.let { slug ->
                groupCards(stats.statsGroup(userId, slug).id, year, state)?.let {
                    it to
                        slug
                }
            }
        val groupView =
            group?.let { (cards, slug) ->
                groups.groupsOf(userId).first { it.slug == slug }.let { YirGroupView(it.id, it.name, cards) }
            }
        val titleIds = titleIds(me) + (group?.first?.let(::titleIds) ?: emptySet())
        val userIds = userIds(me) + (group?.first?.let(::userIds) ?: emptySet())
        return YirResponse(
            year,
            state,
            old,
            null,
            me,
            groupView,
            loader
                .titles(
                    titleIds,
                ).cards,
            users.refs(userIds).associateBy {
                it.id
            },
        )
    }

    /** The person's cards: live in December, else the (frozen) snapshot, generated once. */
    fun mine(
        userId: Long,
        year: Int,
        state: YirState,
    ): YirMe {
        if (state == YirState.FROZEN) snapshots.me(userId, year)?.takeIf { it.frozen }?.let { return it.cards }
        val cards = computeMe(userId, year)
        if (state == YirState.FROZEN) snapshots.saveMe(userId, year, cards, frozen = true)
        return cards
    }

    fun computeMe(
        userId: Long,
        year: Int,
    ): YirMe {
        val me = stats.data(listOf(userId)).getValue(userId)
        val facts = stats.personFacts(userId, me, stats.titles(me))
        return YearReviewCalc.me(year, facts, stats.others(userId))
    }

    fun groupCards(
        groupId: Long,
        year: Int,
        state: YirState,
    ): YirGroup? {
        if (state == YirState.FROZEN) snapshots.group(groupId, year)?.takeIf { it.frozen }?.let { return it.cards }
        val cards = computeGroup(groupId, year)
        if (state == YirState.FROZEN) snapshots.saveGroup(groupId, year, cards, frozen = true)
        return cards
    }

    fun computeGroup(
        groupId: Long,
        year: Int,
    ): YirGroup {
        val group = stats.statsGroup(groupId)
        val all = stats.data(group.members)
        return GroupYearCalc.group(year, stats.groupFacts(group, all), reads.reviewsIn(group.members, year))
    }

    /**
     * Nightly: through December this year's cards are rewritten; on 1 January last year's are
     * written one final time, frozen.
     */
    fun nightly(today: LocalDate): Map<String, Any> {
        val (year, frozen) =
            when {
                today.month == Month.DECEMBER -> today.year to false
                today.dayOfYear == 1 -> today.year - 1 to true
                else -> return mapOf("skipped" to "not December")
            }
        val people = reads.activeIn(year)
        people.forEach { user ->
            val first = !frozen && snapshots.me(user, year) == null
            snapshots.saveMe(user, year, computeMe(user, year), frozen)
            if (first) events.publishEvent(YirSnapshotReady(user, null, year))
        }
        val groupIds = people.flatMap { u -> groups.groupsOf(u).map { it.id } }.toSet()
        groupIds.forEach { group ->
            val first = !frozen && snapshots.group(group, year) == null
            snapshots.saveGroup(group, year, computeGroup(group, year), frozen)
            if (first) events.publishEvent(YirSnapshotReady(null, group, year))
        }
        return mapOf("year" to year, "people" to people.size, "groups" to groupIds.size, "frozen" to frozen)
    }

    private fun titleIds(me: YirMe): Set<Long> =
        setOfNotNull(
            me.number1?.titleId,
            me.letdown?.titleId,
            me.showOfYear?.titleId,
            me.clash?.titleId,
            me.taste?.oldest?.titleId,
        ) + me.seriesNumbers?.finishedShows.orEmpty() + me.seriesNumbers?.stoppedShows.orEmpty()

    private fun titleIds(group: YirGroup): Set<Long> = setOfNotNull(group.favourite?.titleId, group.divisive?.titleId)

    private fun userIds(me: YirMe): Set<Long> =
        setOfNotNull(me.number1?.alsoTop?.userId, me.twin?.best?.userId, me.twin?.worst?.userId)

    private fun userIds(group: YirGroup): Set<Long> {
        val a = group.awards
        return group.totals
            ?.memberIds
            .orEmpty()
            .toSet() +
            setOfNotNull(group.divisive?.low?.userId, group.divisive?.high?.userId) +
            listOfNotNull(a?.strictest, a?.kindest, a?.mostFilms, a?.binger, a?.mostReviews).map { it.userId }
    }
}
