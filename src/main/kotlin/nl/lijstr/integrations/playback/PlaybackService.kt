package nl.lijstr.integrations.playback

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.TitleKind
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.integrations.PlaybackSuggested
import nl.lijstr.integrations.connection.AccountStore
import nl.lijstr.integrations.connection.Connection
import nl.lijstr.integrations.connection.ConnectionStore
import nl.lijstr.integrations.server.RawPlay
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

data class PlaybackOutcome(
    val suggested: Int = 0,
    val joined: Int = 0,
    val logged: Int = 0,
    val skipped: Map<String, Int> = emptyMap(),
) {
    operator fun plus(o: PlaybackOutcome) =
        PlaybackOutcome(
            suggested + o.suggested,
            joined + o.joined,
            logged + o.logged,
            (skipped.keys + o.skipped.keys).associateWith { (skipped[it] ?: 0) + (o.skipped[it] ?: 0) },
        )

    fun summary(): Map<String, Any> = mapOf("suggested" to suggested, "joined" to joined, "logged" to logged) + skipped

    companion object {
        fun skip(reason: String) = PlaybackOutcome(skipped = mapOf(reason to 1))
    }
}

/**
 * Turns finished plays from a server (webhook or poll) into suggestions for the mapped Lijstr user,
 * or logged watches when the connection auto-logs.
 */
@Service
class PlaybackService(
    private val connections: ConnectionStore,
    private val accounts: AccountStore,
    private val store: PlaybackStore,
    private val catalog: Catalog,
    private val users: UserDirectory,
    private val events: ApplicationEventPublisher,
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun record(
        connection: Connection,
        plays: List<RawPlay>,
    ): PlaybackOutcome {
        if (plays.isEmpty()) return PlaybackOutcome()
        val mapped = accounts.confirmed(connection.ownerId, connection.kind)
        val allowed = connections.access(connection.id).toSet() + connection.ownerId
        val permissions = users.facts(mapped.values).mapValues { it.value.permissions }
        return plays.flatMap { it.perEpisode() }.fold(PlaybackOutcome()) { total, play ->
            val userId = mapped[play.serverUserId]
            total +
                when {
                    !play.finished -> PlaybackOutcome.skip("not finished")
                    userId == null -> PlaybackOutcome.skip("account not mapped")
                    userId !in allowed -> PlaybackOutcome.skip("no access")
                    else -> one(connection, userId, permissions[userId].orEmpty(), play)
                }
        }
    }

    private fun one(
        connection: Connection,
        userId: Long,
        permissions: Set<Permission>,
        play: RawPlay,
    ): PlaybackOutcome =
        when (val target = resolve(play, permissions)) {
            is Target.Skip -> PlaybackOutcome.skip(target.reason)
            is Target.Found -> oneByOne(userId) { apply(connection, userId, play, target.titleId, target.episodeId) }
        }

    /** Jellyfin reports one play twice in the same millisecond: the second has to see the first. */
    private fun oneByOne(
        userId: Long,
        record: () -> PlaybackOutcome,
    ): PlaybackOutcome =
        requireNotNull(
            transactions.execute {
                store.lock(userId)
                record()
            },
        )

    private sealed interface Target {
        data class Skip(
            val reason: String,
        ) : Target

        data class Found(
            val titleId: Long,
            val episodeId: Long?,
        ) : Target
    }

    /** Our title (and episode) for a play; permission first, so nobody pulls in titles they can't see. */
    private fun resolve(
        play: RawPlay,
        permissions: Set<Permission>,
    ): Target {
        val kind = if (play.episode) TitleKind.SHOW else TitleKind.MOVIE
        if ((if (play.episode) Permission.SHOWS else Permission.MOVIES) !in
            permissions
        ) {
            return Target.Skip("no permission")
        }
        val ids = if (play.episode) play.showIds else play.ids
        val titleId = ids?.let { catalog.ensureTitle(kind, it.tmdb, it.imdb) }
        return when {
            titleId == null -> Target.Skip("unknown title")
            !play.episode -> Target.Found(titleId, null)
            else -> episodeOf(titleId, play)?.let { Target.Found(titleId, it) } ?: Target.Skip("unknown episode")
        }
    }

    private fun episodeOf(
        titleId: Long,
        play: RawPlay,
    ): Long? =
        if (play.season == null ||
            play.number == null
        ) {
            null
        } else {
            catalog.episode(titleId, play.season, play.number)
        }

    private fun apply(
        connection: Connection,
        userId: Long,
        play: RawPlay,
        titleId: Long,
        episodeId: Long?,
    ): PlaybackOutcome {
        val context = store.context(connection.id, userId, play.serverItemId, titleId, episodeId)
        return when (val decision = PlaybackRules.decide(play.playedAt, context)) {
            is PlaybackDecision.Skip -> {
                PlaybackOutcome.skip(decision.reason)
            }

            is PlaybackDecision.Join -> {
                store.setEpisodes(
                    decision.suggestionId,
                    PlaybackRules.join(context.openSuggestion!!.episodeIds, episodeId),
                )
                store.insertPlay(
                    connection.id,
                    userId,
                    play.serverItemId,
                    titleId,
                    episodeId,
                    play.playedAt,
                    decision.suggestionId,
                )
                autoLog(connection, decision.suggestionId)
                PlaybackOutcome(joined = 1)
            }

            PlaybackDecision.New -> {
                val id = store.newSuggestion(userId, titleId, episodeId, connection.id)
                store.insertPlay(connection.id, userId, play.serverItemId, titleId, episodeId, play.playedAt, id)
                if (autoLog(connection, id)) {
                    PlaybackOutcome(logged = 1)
                } else {
                    afterCommit(PlaybackSuggested(userId, id, titleId, listOfNotNull(episodeId)))
                    PlaybackOutcome(suggested = 1)
                }
            }
        }.also { log.debug("Playback {} on connection {}: {}", play.serverItemId, connection.id, it) }
    }

    /** Listeners only hear about stored suggestions: after the commit when there's a transaction. */
    private fun afterCommit(event: PlaybackSuggested) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() = events.publishEvent(event)
                },
            )
        } else {
            events.publishEvent(event)
        }
    }

    /** With auto-log on, the suggestion is confirmed at once (kept as history, not in the inbox). */
    private fun autoLog(
        connection: Connection,
        suggestionId: Long,
    ): Boolean {
        if (!connection.autoLog) return false
        store.find(suggestionId)?.let { store.confirm(it, null) }
        return true
    }
}
