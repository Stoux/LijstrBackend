package nl.lijstr.movienight.session

import nl.lijstr.movienight.calculation.Source
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_DECK
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_VOTE
import org.jooq.DSLContext
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime

data class DeckCard(
    val position: Int,
    val titleId: Long,
    val source: Source,
)

/** A night's deck and votes. Matches are derived from the votes, never stored. */
@Component
class NightCards(
    private val db: DSLContext,
    private val clock: Clock,
) {
    fun deck(
        nightId: Long,
        from: Int = 0,
        size: Int = Int.MAX_VALUE,
    ): List<DeckCard> =
        db
            .selectFrom(MOVIE_NIGHT_DECK)
            .where(MOVIE_NIGHT_DECK.NIGHT_ID.eq(nightId), MOVIE_NIGHT_DECK.POSITION.ge(from))
            .orderBy(MOVIE_NIGHT_DECK.POSITION)
            .limit(size)
            .fetch { DeckCard(it.position!!, it.titleId!!, Source.of(it.reason!!)) }

    fun size(nightId: Long): Int = db.fetchCount(MOVIE_NIGHT_DECK, MOVIE_NIGHT_DECK.NIGHT_ID.eq(nightId))

    fun deal(
        nightId: Long,
        cards: List<Pair<Long, Source>>,
    ) {
        val start = size(nightId)
        cards.forEachIndexed { i, (titleId, source) ->
            db
                .insertInto(MOVIE_NIGHT_DECK)
                .set(MOVIE_NIGHT_DECK.NIGHT_ID, nightId)
                .set(MOVIE_NIGHT_DECK.POSITION, start + i)
                .set(MOVIE_NIGHT_DECK.TITLE_ID, titleId)
                .set(MOVIE_NIGHT_DECK.REASON, source.code)
                .execute()
        }
    }

    fun dealt(
        nightId: Long,
        titleId: Long,
    ): Boolean =
        db.fetchExists(MOVIE_NIGHT_DECK, MOVIE_NIGHT_DECK.NIGHT_ID.eq(nightId), MOVIE_NIGHT_DECK.TITLE_ID.eq(titleId))

    fun vote(
        nightId: Long,
        memberId: Long,
        titleId: Long,
        yes: Boolean,
    ) {
        val now = OffsetDateTime.now(clock)
        db
            .insertInto(MOVIE_NIGHT_VOTE)
            .set(MOVIE_NIGHT_VOTE.NIGHT_ID, nightId)
            .set(MOVIE_NIGHT_VOTE.MEMBER_ID, memberId)
            .set(MOVIE_NIGHT_VOTE.TITLE_ID, titleId)
            .set(MOVIE_NIGHT_VOTE.YES, yes)
            .set(MOVIE_NIGHT_VOTE.AT, now)
            .onConflict(MOVIE_NIGHT_VOTE.NIGHT_ID, MOVIE_NIGHT_VOTE.MEMBER_ID, MOVIE_NIGHT_VOTE.TITLE_ID)
            .doUpdate()
            .set(MOVIE_NIGHT_VOTE.YES, yes)
            .set(MOVIE_NIGHT_VOTE.AT, now)
            .execute()
    }

    /** Per title: member id to yes/no. */
    fun votes(nightId: Long): Map<Long, Map<Long, Boolean>> =
        db
            .select(MOVIE_NIGHT_VOTE.TITLE_ID, MOVIE_NIGHT_VOTE.MEMBER_ID, MOVIE_NIGHT_VOTE.YES)
            .from(MOVIE_NIGHT_VOTE)
            .where(MOVIE_NIGHT_VOTE.NIGHT_ID.eq(nightId))
            .fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! to it.value3()!! })
            .mapValues { it.value.toMap() }
}
