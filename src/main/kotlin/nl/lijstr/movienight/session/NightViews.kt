package nl.lijstr.movienight.session

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.movienight.calculation.Almost
import nl.lijstr.movienight.calculation.Answers
import nl.lijstr.movienight.calculation.Tally
import nl.lijstr.platform.sse.SseHub
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Just the facts (lijstr-rework.md §5b): no Verwacht, no who-bookmarked-it. */
data class FilmCard(
    val id: Long,
    val title: String,
    val year: Int?,
    val runtime: Int?,
    val genres: List<String>,
    val imdb: Double?,
    val poster: String?,
)

data class NightMember(
    val id: Long,
    val userId: Long?,
    val name: String,
    val host: Boolean,
    val answered: Boolean,
    val swiped: Int,
    val online: Boolean,
)

data class NightGroup(
    val id: Long,
    val name: String,
)

data class TitleVotes(
    val titleId: Long,
    val yes: List<Long>,
)

data class Night(
    val id: Long,
    val code: String,
    val status: NightStatus,
    val hostId: Long,
    val group: NightGroup?,
    /** Your member id; null on the stream, where everyone gets the same event. */
    val me: Long?,
    val members: List<NightMember>,
    val combined: Answers?,
    val matches: List<Long>,
    val almost: List<Almost>,
    val chosenTitleId: Long?,
    val logged: Boolean,
    /** Who said yes to what; only once the night is done. */
    val votes: List<TitleVotes>?,
    val titles: Map<Long, FilmCard>,
)

/** Builds the `Night` everyone sees and pushes it to the night's stream. */
@Component
class NightViews(
    private val store: NightStore,
    private val deckVotes: NightCards,
    private val catalog: Catalog,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val hub: SseHub,
) {
    private val online = ConcurrentHashMap<Long, AtomicInteger>()

    fun topic(nightId: Long) = "movie-night:$nightId"

    fun view(
        night: NightRow,
        me: Long? = null,
    ): Night {
        val members = store.members(night.id).filter { !it.left }
        val votes = deckVotes.votes(night.id)
        val order = deckVotes.deck(night.id).associate { it.titleId to it.position }
        val tally = Tally.of(votes, members.mapTo(mutableSetOf()) { it.id }, order)
        val done = night.status == NightStatus.DONE
        val revealed =
            if (done) {
                votes
                    .map { (t, byMember) -> TitleVotes(t, byMember.filterValues { it }.keys.sorted()) }
                    .filter { it.yes.isNotEmpty() }
                    .sortedBy { order[it.titleId] }
            } else {
                null
            }
        val names = users.refs(members.mapNotNull { it.userId }).associate { it.id to it.displayName }
        val shown =
            tally.matches + tally.almost.map { it.titleId } + listOfNotNull(night.chosenTitleId) +
                revealed.orEmpty().map { it.titleId }
        return Night(
            id = night.id,
            code = night.code,
            status = night.status,
            hostId = night.hostId,
            group =
                night.groupId?.let { g ->
                    groups.groupsOf(night.hostId).firstOrNull { it.id == g }?.let { NightGroup(it.id, it.name) }
                },
            me = me,
            members =
                members.map { m ->
                    NightMember(
                        id = m.id,
                        userId = m.userId,
                        name = m.guestName ?: names[m.userId].orEmpty(),
                        host = m.userId == night.hostId,
                        answered = m.answers != null,
                        swiped = votes.values.count { m.id in it },
                        online = (online[m.id]?.get() ?: 0) > 0,
                    )
                },
            combined = night.combined,
            matches = tally.matches,
            almost = tally.almost,
            chosenTitleId = night.chosenTitleId,
            logged = night.logged,
            votes = revealed,
            titles = cards(shown.toSet()),
        )
    }

    fun cards(ids: Set<Long>): Map<Long, FilmCard> {
        if (ids.isEmpty()) return emptyMap()
        val meta = catalog.listMeta(ids, Lang.NL)
        return meta.titles.mapValues { (_, m) ->
            FilmCard(
                m.id,
                m.title,
                m.year,
                m.runtime,
                m.genres.mapNotNull { meta.genres[it] },
                m.imdb?.toDouble(),
                m.poster,
            )
        }
    }

    /** Pushes the night to everyone listening, after the change commits. */
    fun publish(nightId: Long) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() = push(nightId)
                },
            )
        } else {
            push(nightId)
        }
    }

    private fun push(nightId: Long) {
        if (hub.subscribers(topic(nightId)) > 0) hub.publish(topic(nightId), EVENT, view(store.byId(nightId)))
    }

    fun opened(memberId: Long) {
        online.computeIfAbsent(memberId) { AtomicInteger() }.incrementAndGet()
    }

    fun closed(memberId: Long) {
        online.computeIfPresent(memberId) { _, n -> n.takeIf { it.decrementAndGet() > 0 } }
    }

    companion object {
        const val EVENT = "night"
    }
}
