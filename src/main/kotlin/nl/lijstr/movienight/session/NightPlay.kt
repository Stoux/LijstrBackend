package nl.lijstr.movienight.session

import nl.lijstr.movienight.calculation.Answers
import nl.lijstr.movienight.calculation.Tally
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

data class DeckSlot(
    val position: Int,
    val titleId: Long,
)

data class DeckPage(
    val cards: List<DeckSlot>,
    val titles: Map<Long, FilmCard>,
    /** False only when even the widened pool has nothing left. */
    val more: Boolean,
)

data class VoteResult(
    /** Everyone in the room now said yes to this one. */
    val match: Boolean,
)

/** The host's steps and the swiping itself. */
@Service
class NightPlay(
    private val store: NightStore,
    private val deckVotes: NightCards,
    private val participants: Participants,
    private val views: NightViews,
    private val deck: DeckBuilder,
) {
    @Transactional
    fun questions(code: String): Night = host(code, NightStatus.LOBBY) { store.status(it.id, NightStatus.QUESTIONS) }

    /** Swiping starts with the answers so far, combined strictest-wins, and the first cards. */
    @Transactional
    fun start(code: String): Night =
        host(code, NightStatus.LOBBY, NightStatus.QUESTIONS) { night ->
            val members = store.members(night.id).filter { !it.left }
            val combined = Answers.combine(members.mapNotNull { it.answers })
            store.combined(night.id, combined)
            store.status(night.id, NightStatus.SWIPING)
            deck.extend(night, room(night, members), combined, FIRST_DEAL)
        }

    /** The host picks any dealt title, usually a match or one from "bijna"; that ends the night. */
    @Transactional
    fun pick(
        code: String,
        titleId: Long,
    ): Night =
        host(code, NightStatus.SWIPING) { night ->
            if (!deckVotes.dealt(night.id, titleId)) throw ApiException(ErrorCode.NOT_FOUND)
            store.pick(night.id, titleId)
        }

    /** Done without a pick. */
    @Transactional
    fun end(code: String): Night =
        host(code, NightStatus.LOBBY, NightStatus.QUESTIONS, NightStatus.SWIPING) { store.pick(it.id, null) }

    /** Cards from [from]; deals more when someone gets close to the end. Same order for everyone. */
    @Transactional
    fun deck(
        code: String,
        guestToken: String?,
        from: Int,
        size: Int,
    ): DeckPage {
        val p = participants.of(code, guestToken)
        val night = p.night
        if (night.status !in DEALT) throw ApiException(ErrorCode.CONFLICT)
        val want = from + size + AHEAD
        val dealt = deckVotes.size(night.id)
        if (night.status == NightStatus.SWIPING && want > dealt && !night.exhausted) {
            val members = store.members(night.id).filter { !it.left }
            deck.extend(night, room(night, members), night.combined ?: Answers(), maxOf(NEXT_DEAL, want - dealt))
        }
        val page = deckVotes.deck(night.id, from, size)
        return DeckPage(
            cards = page.map { DeckSlot(it.position, it.titleId) },
            titles = views.cards(page.mapTo(mutableSetOf()) { it.titleId }),
            more = deckVotes.size(night.id) > from + page.size || !store.byId(night.id).exhausted,
        )
    }

    @Transactional
    fun vote(
        code: String,
        guestToken: String?,
        titleId: Long,
        yes: Boolean,
    ): VoteResult {
        val p = participants.of(code, guestToken)
        if (p.night.status != NightStatus.SWIPING) throw ApiException(ErrorCode.CONFLICT)
        if (!deckVotes.dealt(p.night.id, titleId)) throw ApiException(ErrorCode.NOT_FOUND)
        deckVotes.vote(p.night.id, p.member.id, titleId, yes)
        val members = store.members(p.night.id).filter { !it.left }.mapTo(mutableSetOf()) { it.id }
        val match = titleId in Tally.of(deckVotes.votes(p.night.id), members, emptyMap()).matches
        views.publish(p.night.id)
        return VoteResult(match)
    }

    private fun host(
        code: String,
        vararg from: NightStatus,
        step: (NightRow) -> Unit,
    ): Night {
        val p = participants.host(code)
        if (p.night.status !in from) throw ApiException(ErrorCode.CONFLICT)
        step(p.night)
        views.publish(p.night.id)
        return views.view(store.byId(p.night.id), p.member.id)
    }

    private fun room(
        night: NightRow,
        members: List<MemberRow>,
    ) = Room(members.mapNotNull { it.userId }, night.groupId)

    private companion object {
        const val FIRST_DEAL = 30
        const val NEXT_DEAL = 20
        const val AHEAD = 10
        val DEALT = setOf(NightStatus.SWIPING, NightStatus.DONE)
    }
}
