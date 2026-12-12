package nl.lijstr.opinions.series

import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.tables.records.TitleStateRecord
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Progress
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.SeasonState
import nl.lijstr.watching.calculation.ShowFacts
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Viewing
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** Everything about one person and one show that the pages need. */
data class PersonShow(
    val userId: Long,
    val titleId: Long,
    val answer: Answer,
    val wantToSee: Boolean,
    val viewing: Viewing,
    val progress: Progress,
    /** Seen share per season number. */
    val seasonPct: Map<Int, Int>,
    val states: List<SeasonState>,
) {
    /** Tracked = anything to show in a list: progress, vague seasons, an answer or a bookmark. */
    val tracked: Boolean get() = progress.seen > 0 || states.isNotEmpty() || answer != Answer.NONE || wantToSee
}

/** Puts watches, season states and title state together into progress (calculations.md §6). */
@Service
class SeriesProgress(
    private val db: DSLContext,
    private val catalog: ShowCatalogReads,
    private val watches: EpisodeWatches,
    private val users: UserDirectory,
    private val clock: Clock,
) {
    fun of(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, PersonShow> {
        if (userIds.isEmpty() || titleIds.isEmpty()) return emptyMap()
        val facts = facts(titleIds)
        val seen = watches.of(userIds, titleIds)
        val seasonNumbers = catalog.seasonNumbers(titleIds)
        val states =
            watches
                .seasonStates(userIds, seasonNumbers.keys)
                .groupBy({ it.userId to seasonNumbers.getValue(it.seasonId).first }, {
                    SeasonState(seasonNumbers.getValue(it.seasonId).second, it.kind, it.upto)
                })
        val titleStates = titleStates(userIds, titleIds)
        val specials = users.includingSpecials(userIds)
        val today = today()
        return userIds
            .flatMap { u -> titleIds.map { u to it } }
            .associateWith { key ->
                val (user, title) = key
                val state = titleStates[key]
                val viewing =
                    Viewing(
                        watched = seen[key]?.episodes.orEmpty(),
                        states = states[key].orEmpty(),
                        statusSet = ShowStatus.of(state?.showStatus),
                        lastAt = seen[key]?.lastAt,
                        includeSpecials = state?.includeSpecials ?: (user in specials),
                    )
                val show = facts.getValue(title)
                PersonShow(
                    userId = user,
                    titleId = title,
                    answer = Answer.of(state?.answer),
                    wantToSee = state?.wantToSee ?: false,
                    viewing = viewing,
                    progress = Progresses.of(show, viewing, today),
                    seasonPct = Progresses.seasonPct(show, viewing, today),
                    states = viewing.states,
                )
            }
    }

    fun facts(titleIds: Collection<Long>): Map<Long, ShowFacts> {
        val info = catalog.info(titleIds)
        val episodes = catalog.skeletons(titleIds)
        return titleIds.associateWith {
            ShowFacts(episodes[it].orEmpty(), info[it]?.running ?: true, info[it]?.anthology ?: false)
        }
    }

    fun today(): LocalDate = LocalDate.now(clock.withZone(AMSTERDAM))

    private fun titleStates(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
    ): Map<Pair<Long, Long>, TitleStateRecord> =
        db
            .selectFrom(TITLE_STATE)
            .where(TITLE_STATE.USER_ID.`in`(userIds), TITLE_STATE.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())))
            .fetch()
            .associateBy { it.userId to it.titleId }

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
