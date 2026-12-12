package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.opinions.EpisodesWatched
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.opinions.RatingSaved
import nl.lijstr.opinions.ReactionAdded
import nl.lijstr.opinions.ShowStatusChanged
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.ScoreKind
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.write.LogMode
import nl.lijstr.opinions.write.OpinionStore
import nl.lijstr.opinions.write.RatingInput
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.Tokens
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Ep
import nl.lijstr.watching.calculation.Progress
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.SeasonStateKind
import nl.lijstr.watching.calculation.ShowFacts
import nl.lijstr.watching.calculation.ShowStatus
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class MyEpisode(
    val id: Long,
    val seen: Boolean,
    val s: Double?,
    val t: Int?,
    val reactions: List<String>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Finale(
    val n: Int,
    /** Your calculated season score, to prefill "Seizoen N uitgekeken". */
    val calculated: Double?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CheckinResult(
    val watchId: Long,
    val mine: MyEpisode,
    val progress: Progress,
    val upNext: Ep?,
    val finale: Finale?,
    val seriesEnd: Boolean,
)

data class NewSeasonState(
    val n: Int,
    /** null clears the season. */
    val state: SeasonStateKind?,
    val upto: Int?,
)

/** Your own series writes: check-in, episode opinions, bulk season states, show and season logs. */
@Service
class SeriesWrites(
    private val catalog: ShowCatalogReads,
    private val watches: EpisodeWatches,
    private val episodeOpinions: EpisodeOpinions,
    private val store: OpinionStore,
    private val progress: SeriesProgress,
    private val scoring: ShowScoring,
    private val myShows: MyShows,
    private val transactions: TransactionTemplate,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    private val undos: Cache<String, Undo> =
        Caffeine
            .newBuilder()
            .expireAfterWrite(
                UNDO_TTL,
            ).maximumSize(UNDO_MAX)
            .build()

    fun checkin(
        userId: Long,
        episodeId: Long,
        at: OffsetDateTime?,
        inRun: Boolean,
    ): CheckinResult {
        val episode = catalog.episode(episodeId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val run =
            if (inRun) {
                watches.activeRuns(listOf(userId), listOf(episode.titleId))[userId to episode.titleId]?.id
                    ?: throw ApiException(ErrorCode.BAD_REQUEST, "No rewatch running", "no_run")
            } else {
                null
            }
        val before = seen(userId, episode.titleId)
        val watchId = markSeen(userId, episode, at, run)
        events.publishEvent(EpisodesWatched(userId, episode.titleId, listOf(episode.id), rewatch = run != null))
        changed(userId, episode.titleId)
        val my = myShows.of(userId, episode.titleId)
        val facts = progress.facts(listOf(episode.titleId)).getValue(episode.titleId)
        val today = progress.today()
        val seasonDone = run == null && completesSeason(facts, episode, before, seen(userId, episode.titleId), today)
        val seriesEnd = run == null && my.progress.aired > 0 && my.progress.seen == my.progress.aired && !facts.running
        statusChange(started = run == null && before.isEmpty(), seriesEnd)?.let {
            events.publishEvent(ShowStatusChanged(userId, episode.titleId, it))
        }
        return CheckinResult(
            watchId = watchId,
            mine = episode(userId, episodeId),
            progress = my.run?.progress ?: my.progress,
            upNext = my.upNext,
            finale = if (seasonDone) Finale(episode.season, calculatedSeason(userId, episode, facts, today)) else null,
            seriesEnd = seriesEnd,
        )
    }

    private fun markSeen(
        userId: Long,
        episode: EpisodeRow,
        at: OffsetDateTime?,
        run: Long?,
    ): Long =
        requireNotNull(
            transactions.execute {
                val state = store.stateForUpdate(userId, episode.titleId)
                if (state.answer != Answer.YES.code) state.answeredAt = OffsetDateTime.now(clock)
                state.answer = Answer.YES.code
                state.wantToSee = false
                // Checking in again means you're watching: a stop or archive you set ends.
                if (state.showStatus in
                    listOf(ShowStatus.STOPPED.code, ShowStatus.ARCHIVED.code)
                ) {
                    state.showStatus = null
                }
                state.store()
                watches.checkin(userId, episode.titleId, episode.id, at, run)
            },
        )

    /** Your calculated score for the season, to prefill the finale; thumbs never become a number. */
    private fun calculatedSeason(
        userId: Long,
        episode: EpisodeRow,
        facts: ShowFacts,
        today: LocalDate,
    ): Double? {
        val score =
            scoring
                .of(
                    listOf(userId),
                    mapOf(episode.titleId to facts),
                    today,
                )[userId to episode.titleId]
                ?.seasons
                ?.get(episode.season)
        return score?.value?.takeIf { score.kind != ScoreKind.THUMBS }
    }

    fun opinion(
        userId: Long,
        episodeId: Long,
        score: Double?,
        thumb: Int?,
    ): MyEpisode {
        val episode = catalog.episode(episodeId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (score != null && !Scores.isValid(score)) bad("invalid_score", "Score 1.0-10.0")
        if (thumb != null && thumb != 1 && thumb != -1) bad("invalid_thumb", "Thumb 1 or -1")
        episodeOpinions.set(userId, episodeId, score, thumb)
        changed(userId, episode.titleId)
        return episode(userId, episodeId)
    }

    fun react(
        userId: Long,
        episodeId: Long,
        emoji: String,
        on: Boolean,
    ): MyEpisode {
        val episode = catalog.episode(episodeId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (emoji.isBlank() || emoji.length > EMOJI_MAX || emoji.any { it.isLetterOrDigit() }) {
            throw ApiException(ErrorCode.BAD_REQUEST, "One emoji", "invalid_emoji")
        }
        episodeOpinions.react(userId, episodeId, emoji, on)
        if (on) events.publishEvent(ReactionAdded(userId, "episode", episodeId, emoji, null, episode.titleId))
        changed(userId, episode.titleId)
        return episode(userId, episodeId)
    }

    /** "Hele serie in één keer": season states plus the series answer. */
    fun seasons(
        userId: Long,
        titleId: Long,
        answer: Answer?,
        states: List<NewSeasonState>,
    ): MyShow {
        val seasons = storedSeasons(titleId, states)
        return write(userId, titleId) {
            states.forEach { watches.setSeasonState(userId, seasons.getValue(it.n), it.state, it.upto) }
            val state = store.stateForUpdate(userId, titleId)
            val seen = states.any { it.state == SeasonStateKind.ALL || it.state == SeasonStateKind.UPTO }
            val newAnswer = answer ?: if (seen) Answer.YES else null
            newAnswer?.let {
                if (it.code != state.answer) state.answeredAt = OffsetDateTime.now(clock)
                state.answer = it.code
                if (it == Answer.YES) state.wantToSee = false
            }
            state.store()
        }
    }

    /** Series or season score + review; [stop] also sets your status to stopped. */
    fun log(
        userId: Long,
        titleId: Long,
        season: Int?,
        mode: LogMode,
        rating: RatingInput?,
        stop: Boolean,
    ): MyShow {
        val seasonId =
            season?.let { n ->
                val row =
                    catalog.seasons(titleId).firstOrNull { it.number == n } ?: throw ApiException(ErrorCode.NOT_FOUND)
                row.id ?: bad(NOT_STORED, "Season $n only exists in the episode group")
            }
        rating?.score?.let { if (!Scores.isValid(it)) bad("invalid_score", "Score 1.0-10.0") }
        if (catalog.info(listOf(titleId)).isEmpty()) bad("not_found", "Unknown show", ErrorCode.NOT_FOUND)
        return write(userId, titleId) {
            if (mode != LogMode.UNCHANGED) rate(userId, titleId, season to seasonId, mode, rating)
            if (stop) {
                val state = store.stateForUpdate(userId, titleId)
                state.showStatus = ShowStatus.STOPPED.code
                state.store()
                events.publishEvent(ShowStatusChanged(userId, titleId, STOPPED))
            }
        }
    }

    /** [season]: the effective number and its stored id, both null for the series. */
    private fun rate(
        userId: Long,
        titleId: Long,
        season: Pair<Int?, Long?>,
        mode: LogMode,
        rating: RatingInput?,
    ) {
        val now = OffsetDateTime.now(clock)
        val saved =
            when {
                rating == null || (rating.score == null && rating.review.isNullOrBlank()) -> {
                    null.also { store.deleteLatest(userId, titleId, season.second) }
                }

                mode == LogMode.NEW -> {
                    store.newVersion(userId, titleId, rating, now, season.second)
                }

                else -> {
                    store.editLatest(userId, titleId, rating, now, season.second)
                }
            }
        saved?.let {
            val record = it.record
            val review = !record.review.isNullOrBlank()
            events.publishEvent(
                RatingSaved(userId, titleId, season.first, record.id, record.score?.toDouble(), review, it.fresh),
            )
        }
    }

    /** [status] / [includeSpecials]: absent = leave, `auto` = back to derived / your default. */
    fun settings(
        userId: Long,
        titleId: Long,
        status: String?,
        includeSpecials: String?,
    ): MyShow {
        if (catalog.info(listOf(titleId)).isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        val newStatus = status?.let { if (it == AUTO) null else settable(it) }
        return write(userId, titleId) {
            val state = store.stateForUpdate(userId, titleId)
            if (newStatus == ShowStatus.STOPPED && state.showStatus != newStatus.code) {
                events.publishEvent(ShowStatusChanged(userId, titleId, STOPPED))
            }
            if (status != null) state.showStatus = newStatus?.code
            includeSpecials?.let { state.includeSpecials = if (it == AUTO) null else it == "on" }
            state.store()
        }
    }

    fun startRun(
        userId: Long,
        titleId: Long,
    ): MyShow {
        if (catalog.info(listOf(titleId)).isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        watches.startRun(userId, titleId)
            ?: throw ApiException(ErrorCode.CONFLICT, "A rewatch is already running", "run_running")
        changed(userId, titleId)
        return myShows.of(userId, titleId)
    }

    fun stopRun(
        userId: Long,
        titleId: Long,
    ): MyShow {
        if (!watches.finishRun(userId, titleId)) throw ApiException(ErrorCode.NOT_FOUND)
        changed(userId, titleId)
        return myShows.of(userId, titleId)
    }

    fun undo(
        userId: Long,
        token: String,
    ): MyShow {
        val undo =
            undos.getIfPresent(token)?.takeIf { it.userId == userId }
                ?: throw ApiException(ErrorCode.NOT_FOUND, "Nothing to undo")
        undos.invalidate(token)
        transactions.executeWithoutResult { undo.restore() }
        changed(userId, undo.titleId)
        return myShows.of(userId, undo.titleId)
    }

    fun episode(
        userId: Long,
        episodeId: Long,
    ): MyEpisode {
        val episode = catalog.episode(episodeId) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val mark = episodeOpinions.marks(listOf(userId), listOf(episodeId)).firstOrNull()
        val seen = episodeId in seen(userId, episode.titleId)
        return MyEpisode(
            episodeId,
            seen,
            mark?.score,
            mark?.thumb,
            episodeOpinions.reactions(listOf(userId), listOf(episodeId))[
                userId to
                    episodeId,
            ].orEmpty(),
        )
    }

    private fun seen(
        userId: Long,
        titleId: Long,
    ): Set<Long> {
        val person = progress.of(listOf(userId), listOf(titleId)).getValue(userId to titleId)
        return Progresses.seenIds(progress.facts(listOf(titleId)).getValue(titleId), person.viewing)
    }

    /** True when [episode] was the last unseen aired episode of its season. */
    private fun completesSeason(
        facts: ShowFacts,
        episode: EpisodeRow,
        before: Set<Long>,
        after: Set<Long>,
        today: LocalDate,
    ): Boolean {
        val aired =
            facts.episodes.filter {
                it.season == episode.season &&
                    it.airDate?.let { d -> !d.isAfter(today) } ?: false
            }
        return episode.id !in before && aired.isNotEmpty() && aired.all { it.id in after }
    }

    private fun write(
        userId: Long,
        titleId: Long,
        change: () -> Unit,
    ): MyShow {
        val token = Tokens.random()
        val before = transactions.execute { snapshot(userId, titleId).also { change() } }
        undos.put(token, requireNotNull(before))
        changed(userId, titleId)
        return myShows.of(userId, titleId).copy(undo = token)
    }

    /** Season number to stored season id, after checking every state in [states] can be kept. */
    private fun storedSeasons(
        titleId: Long,
        states: List<NewSeasonState>,
    ): Map<Int, Long> {
        val all = catalog.seasons(titleId)
        if (all.isEmpty()) throw ApiException(ErrorCode.NOT_FOUND)
        val seasons = all.mapNotNull { s -> s.id?.let { s.number to it } }.toMap()
        states.forEach {
            if (all.none { s -> s.number == it.n }) bad("unknown_season", "Unknown season ${it.n}")
            if (it.n !in seasons) bad(NOT_STORED, "Season ${it.n} only exists in the episode group")
            if (it.state == SeasonStateKind.UPTO && (it.upto ?: 0) < 1) bad("invalid_upto", "upto needs an episode")
        }
        return seasons
    }

    private fun snapshot(
        userId: Long,
        titleId: Long,
    ): Undo {
        val opinions = store.snapshot(userId, titleId)
        val seasonIds = catalog.seasons(titleId).mapNotNull { it.id }
        val states = watches.seasonStates(listOf(userId), seasonIds)
        return Undo(userId, titleId) {
            store.restore(userId, titleId, opinions)
            seasonIds.forEach { id -> watches.setSeasonState(userId, id, null, null) }
            states.forEach { watches.setSeasonState(userId, it.seasonId, it.kind, it.upto) }
        }
    }

    private fun settable(code: String): ShowStatus =
        ShowStatus.of(code)?.takeIf { it != ShowStatus.ASKED }
            ?: throw ApiException(ErrorCode.BAD_REQUEST, "Unknown status", "invalid_status")

    private fun changed(
        userId: Long,
        titleId: Long,
    ) = events.publishEvent(OpinionChanged(userId, titleId))

    private class Undo(
        val userId: Long,
        val titleId: Long,
        val restore: () -> Unit,
    )

    private companion object {
        val UNDO_TTL: Duration = Duration.ofMinutes(10)
        const val UNDO_MAX = 10_000L
        const val EMOJI_MAX = 16
        const val AUTO = "auto"

        // A season an episode group adds beyond TMDB's own: nothing stored to hang a rating or state on.
        const val NOT_STORED = "season_not_stored"

        // ShowStatusChanged.change for stops
        const val STOPPED = "stopped"
    }
}

private fun bad(
    reason: String,
    message: String,
    code: ErrorCode = ErrorCode.BAD_REQUEST,
): Nothing = throw ApiException(code, message, reason)

/** What a check-in says about the show for the feed: its first episode, or the end of an ended one. */
private fun statusChange(
    started: Boolean,
    seriesEnd: Boolean,
): String? =
    when {
        started -> "started"
        seriesEnd -> "finished"
        else -> null
    }
