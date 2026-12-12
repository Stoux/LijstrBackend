package nl.lijstr.movienight.session

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.integrations.ServerLibrary
import nl.lijstr.movienight.calculation.Answers
import nl.lijstr.movienight.calculation.Candidate
import nl.lijstr.movienight.calculation.Deck
import nl.lijstr.movienight.calculation.RoomExpected
import nl.lijstr.movienight.calculation.Source
import nl.lijstr.movienight.read.RoomReads
import org.springframework.stereotype.Component

/** Who's in the room and whose taste counts. */
data class Room(
    /** Account members in the room now. */
    val accounts: List<Long>,
    val groupId: Long?,
)

/**
 * Deals the deck (lijstr-rework.md §5b): the room's Wil zien, then the group's list, then TMDB
 * trending / popular / top, ranked by the room's Verwacht. Shelves are only pulled into the
 * catalog once the room's own titles run short.
 */
@Component
class DeckBuilder(
    private val store: NightStore,
    private val deckVotes: NightCards,
    private val reads: RoomReads,
    private val catalog: Catalog,
    private val servers: ServerLibrary,
    private val visibility: VisibilityService,
    private val lists: GroupLists,
) {
    /** Deals up to [size] more cards; returns how many it dealt. */
    fun extend(
        night: NightRow,
        room: Room,
        answers: Answers,
        size: Int,
    ): Int {
        if (night.exhausted) return 0
        val dealt = deckVotes.deck(night.id).mapTo(mutableSetOf()) { it.titleId }
        val wants = reads.wants(room.accounts)
        val listed = room.groupId?.let { g -> lists.titles(g).map { it.titleId } }.orEmpty()
        val own = (wants.keys.map { it to Source.WANTS } + listed.map { it to Source.GROUP }).distinctBy { it.first }
        val base = candidates(own, room, wants, dealt)
        var (cards, level) = Deck.next(base, answers, dealt, night.widened, size)
        if (cards.size < size || level > night.widened) {
            val known = dealt + own.map { it.first }
            val discover = discover().filter { it !in known }.map { it to Source.DISCOVER }
            val all = base + candidates(discover, room, wants, dealt)
            val again = Deck.next(all, answers, dealt, night.widened, size)
            cards = again.first
            level = again.second
        }
        deckVotes.deal(night.id, cards.map { it.titleId to it.source })
        store.widened(night.id, level, cards.size < size && level >= Deck.MAX_WIDENED)
        return cards.size
    }

    private fun candidates(
        ids: List<Pair<Long, Source>>,
        room: Room,
        wants: Map<Long, Set<Long>>,
        dealt: Set<Long>,
    ): List<Candidate> {
        val open = ids.filter { it.first !in dealt }
        if (open.isEmpty()) return emptyList()
        val meta = catalog.listMeta(open.map { it.first }, Lang.NL).titles.filterValues { it.kind == TitleKind.MOVIE }
        val titleIds = meta.keys
        val seen = reads.seen(room.accounts, titleIds)
        val sharers = room.groupId?.let { visibility.sharedOwners(ContentKind.MOVIES, it, true) }.orEmpty()
        val scores = reads.filmScores((room.accounts + sharers).toSet())
        val groupMeans =
            scores
                .filter { it.userId in sharers && it.titleId in titleIds }
                .groupBy { it.titleId }
                .mapValues { (_, ss) -> ss.map { it.score }.average() }
        val expected = RoomExpected.of(room.accounts, sharers, scores, meta.mapValues { it.value.imdb?.toDouble() })
        val onServer =
            room.accounts
                .flatMap {
                    servers
                        .serverAvailability(titleIds, it)
                        .filterValues { c ->
                            c.isNotEmpty()
                        }.keys
                }.toSet()
        return open.mapNotNull { (id, source) ->
            meta[id]
                ?.let { m -> candidate(m, source, id in onServer, wants[id].orEmpty(), seen[id].orEmpty(), room) }
                ?.copy(groupMean = groupMeans[id], expected = expected[id])
        }
    }

    private fun candidate(
        m: FilmMeta,
        source: Source,
        server: Boolean,
        wants: Set<Long>,
        seen: Set<Long>,
        room: Room,
    ) = Candidate(
        titleId = m.id,
        source = source,
        runtime = m.runtime,
        genres = m.genres,
        watchableNow = server || m.providers.isNotEmpty(),
        wants = wants.count { it in room.accounts },
        seenBy = seen.count { it in room.accounts },
    )

    /** The shelves' films in our catalog, pulled in when new; skipped while TMDB is off or failing. */
    private fun discover(): List<Long> =
        SHELVES
            .flatMap { catalog.shelf(it, TitleKind.MOVIE, Lang.NL) }
            .distinctBy { it.tmdbId }
            .mapNotNull { card ->
                card.id
                    ?: runCatching { catalog.ensureTitle(TitleKind.MOVIE, card.tmdbId) }.getOrNull()
            }

    private companion object {
        val SHELVES = listOf(Shelf.TRENDING, Shelf.POPULAR, Shelf.TOP)
    }
}
